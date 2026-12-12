package com.hjl.ojcodesandbox.sandbox.cache;

import com.hjl.ojcodesandbox.model.ExecuteCaseRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.attribute.FileTime;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class CaseInputCacheTest {

    @TempDir
    Path directory;

    private static String hashOf(String input) {
        return CaseInputCache.sha256Hex(input.getBytes(StandardCharsets.UTF_8));
    }

    private static ExecuteCaseRequest hashOnly(String input) {
        return ExecuteCaseRequest.builder().inputHash(hashOf(input)).build();
    }

    private static ExecuteCaseRequest withInput(String input) {
        return ExecuteCaseRequest.builder().input(input).inputHash(hashOf(input)).build();
    }

    @Test
    void theHashIsTheSha256OfTheUtf8Bytes() {
        // 和后端（Hutool DigestUtil、MySQL 的 SHA2）一样
        assertEquals("ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad", hashOf("abc"));
    }

    @Test
    void reportsWhatIsMissingAndUsesWhatWasSentAlong() throws IOException {
        CaseInputCache cache = new CaseInputCache(directory.toString(), 1024);
        List<ExecuteCaseRequest> first = Arrays.asList(hashOnly("1\n2\n"), hashOnly("3\n4\n"), hashOnly("1\n2\n"),
                ExecuteCaseRequest.builder().input("没有指纹\n").build());

        assertEquals(Arrays.asList(hashOf("1\n2\n"), hashOf("3\n4\n")), cache.resolve(first));

        List<ExecuteCaseRequest> refill = Arrays.asList(withInput("1\n2\n"), withInput("3\n4\n"));
        assertTrue(cache.resolve(refill).isEmpty());
        // 带来的原文存进了缓存，请求里换成文件
        assertNull(refill.get(0).getInput());
        assertArrayEquals("1\n2\n".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(refill.get(0).getInputFile()));

        List<ExecuteCaseRequest> later = Arrays.asList(hashOnly("3\n4\n"), hashOnly("1\n2\n"));
        assertTrue(cache.resolve(later).isEmpty());
        assertArrayEquals("3\n4\n".getBytes(StandardCharsets.UTF_8), Files.readAllBytes(later.get(0).getInputFile()));
    }

    @Test
    void refusesAMalformedHashOrAnInputThatDoesNotMatchIt() throws IOException {
        CaseInputCache cache = new CaseInputCache(directory.toString(), 1024);

        assertThrows(IllegalArgumentException.class, () -> cache.resolve(Collections.singletonList(
                ExecuteCaseRequest.builder().inputHash("../etc/passwd").build())));
        assertThrows(IllegalArgumentException.class, () -> cache.resolve(Collections.singletonList(
                ExecuteCaseRequest.builder().input("1\n").inputHash(hashOf("2\n")).build())));
        assertNull(cache.find(hashOf("1\n")));
    }

    @Test
    void dropsTheLeastRecentlyUsedWhenFull() throws IOException {
        CaseInputCache cache = new CaseInputCache(directory.toString(), 20);
        Path oldest = cache.store(hashOf("aaaaaaaa"), "aaaaaaaa");
        Path used = cache.store(hashOf("bbbbbbbb"), "bbbbbbbb");
        Files.setLastModifiedTime(oldest, FileTime.fromMillis(1_000L));
        Files.setLastModifiedTime(used, FileTime.fromMillis(2_000L));
        // b 又用了一次，比 a 新
        assertNotNull(cache.find(hashOf("bbbbbbbb")));

        Path newest = cache.store(hashOf("cccccccc"), "cccccccc");

        assertFalse(Files.exists(oldest));
        assertTrue(Files.exists(used));
        assertTrue(Files.exists(newest));
    }

    @Test
    void keepsWhatWasCachedAcrossRestartsAndCleansHalfWrittenFiles() throws IOException {
        new CaseInputCache(directory.toString(), 1024).store(hashOf("1\n"), "1\n");
        Path leftover = Files.createTempFile(directory, "half", ".tmp");

        CaseInputCache restarted = new CaseInputCache(directory.toString(), 1024);

        assertNotNull(restarted.find(hashOf("1\n")));
        assertFalse(Files.exists(leftover));
    }
}
