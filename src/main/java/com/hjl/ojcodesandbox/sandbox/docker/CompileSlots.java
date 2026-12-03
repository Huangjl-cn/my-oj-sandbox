package com.hjl.ojcodesandbox.sandbox.docker;

import com.hjl.ojcodesandbox.model.QuestionSubmitLanguageEnum;

import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 编译名额：整个沙箱同一时间最多 {@link #TOTAL} 份编译（不分语言），保护服务器内存。
 *
 * <p>正常的编译内存峰值都在 60MB 以内，两份同时编译没有压力；直接 include nlohmann/json 的 C++ 代码一份要 150MB 左右，
 * 占满全部名额单独编译。名额按先来后到发（公平锁），等全部名额的请求不会被后来的小编译一直插队。
 * 只管编译这一步，运行用例不受限制。
 */
final class CompileSlots {

    static final int TOTAL = 2;

    private static final String HEAVY_CPP_HEADER = "nlohmann/json.hpp";

    private final Semaphore semaphore = new Semaphore(TOTAL, true);

    /**
     * 这份代码编译时占几个名额
     */
    static int permitsFor(QuestionSubmitLanguageEnum language, String code) {
        boolean heavy = language == QuestionSubmitLanguageEnum.CPLUSPLUS && code != null
                && code.contains(HEAVY_CPP_HEADER);
        return heavy ? TOTAL : 1;
    }

    /**
     * 等名额，最多等 timeoutMillis；等到返回 true，之后必须 release 同样的个数
     */
    boolean acquire(int permits, long timeoutMillis) throws InterruptedException {
        return semaphore.tryAcquire(permits, timeoutMillis, TimeUnit.MILLISECONDS);
    }

    void release(int permits) {
        semaphore.release(permits);
    }

    /**
     * 有没有请求在等名额（测试用）
     */
    boolean hasWaiters() {
        return semaphore.hasQueuedThreads();
    }
}
