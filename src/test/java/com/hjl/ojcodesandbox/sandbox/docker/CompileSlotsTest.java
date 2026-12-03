package com.hjl.ojcodesandbox.sandbox.docker;

import com.hjl.ojcodesandbox.model.QuestionSubmitLanguageEnum;
import org.junit.jupiter.api.Test;

import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CompileSlotsTest {

    @Test
    void cppThatIncludesNlohmannTakesEverySlot() {
        assertEquals(CompileSlots.TOTAL, CompileSlots.permitsFor(QuestionSubmitLanguageEnum.CPLUSPLUS,
                "#include <nlohmann/json.hpp>\nint main() {}"));
        assertEquals(1, CompileSlots.permitsFor(QuestionSubmitLanguageEnum.CPLUSPLUS,
                "#include <oj/io.hpp>\nint main() {}"));
        assertEquals(1, CompileSlots.permitsFor(QuestionSubmitLanguageEnum.PYTHON, "# nlohmann/json.hpp"));
        assertEquals(1, CompileSlots.permitsFor(QuestionSubmitLanguageEnum.CPLUSPLUS, null));
    }

    @Test
    void letsTwoOrdinaryCompilationsRunTogether() throws InterruptedException {
        CompileSlots slots = new CompileSlots();

        assertTrue(slots.acquire(1, 0L));
        assertTrue(slots.acquire(1, 0L));
        assertFalse(slots.acquire(1, 10L));

        slots.release(1);
        assertTrue(slots.acquire(1, 0L));
    }

    @Test
    void heavyCompilationWaitsForEverySlotAndIsNotOvertaken() throws Exception {
        CompileSlots slots = new CompileSlots();
        assertTrue(slots.acquire(1, 0L));
        ExecutorService executor = Executors.newSingleThreadExecutor();
        try {
            CountDownLatch acquired = new CountDownLatch(1);
            Future<Boolean> heavy = executor.submit(() -> {
                boolean got = slots.acquire(CompileSlots.TOTAL, 5_000L);
                acquired.countDown();
                return got;
            });
            long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!slots.hasWaiters() && System.nanoTime() < deadline) {
                Thread.sleep(5L);
            }
            assertTrue(slots.hasWaiters());

            // 还有一个空名额，但排在前面的重编译在等全部名额，后来的不能插队
            assertFalse(slots.acquire(1, 50L));
            assertEquals(1L, acquired.getCount());

            slots.release(1);
            assertTrue(heavy.get(5, TimeUnit.SECONDS));
            assertFalse(slots.acquire(1, 0L));
            slots.release(CompileSlots.TOTAL);
            assertTrue(slots.acquire(CompileSlots.TOTAL, 0L));
        } finally {
            executor.shutdownNow();
        }
    }
}
