package com.hjl.ojcodesandbox.sandbox.cache;

import com.hjl.ojcodesandbox.model.ExecuteCaseRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.FileTime;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

/**
 * 用例输入的缓存（v2 接口）：按标准输入的 SHA-256 存在磁盘上（文件名就是指纹）。
 *
 * <p>判题请求只带指纹，不用每次把整道题的输入（最多十几 MB）发过来、验签、解析成字符串，再写成文件：
 * 缓存里有的直接复制成用例的输入文件，不经过堆。缓存里没有的不执行，告诉调用方缺哪些，调用方带上原文再发一次，
 * 顺便存进缓存。
 *
 * <p>总量超过 codesandbox.case-cache.max-bytes 时，按最后用到的时间删最旧的，删到上限的九成。
 * 删掉了也没关系，下次补发就是。默认放在工作目录下的 case-cache（服务器上是 /var/lib/oj-code-sandbox，和 tmpCode 一样
 * 在磁盘上、服务有写权限），沙箱重启后还在。不放系统临时目录：服务开了 PrivateTmp，重启就清空，而且服务器的 /tmp 是内存盘。
 */
@Slf4j
@Component
public class CaseInputCache {

    private static final Pattern HASH = Pattern.compile("[0-9a-f]{64}");

    private static final String TEMP_SUFFIX = ".tmp";

    private final Path directory;

    private final long maxBytes;

    private long totalBytes;

    public CaseInputCache(@Value("${codesandbox.case-cache.dir:}") String dir,
                          @Value("${codesandbox.case-cache.max-bytes:268435456}") long maxBytes) throws IOException {
        if (maxBytes <= 0L) {
            throw new IllegalArgumentException("codesandbox.case-cache.max-bytes 必须 > 0");
        }
        this.directory = dir == null || dir.trim().isEmpty()
                ? Paths.get(System.getProperty("user.dir"), "case-cache")
                : Paths.get(dir.trim());
        this.maxBytes = maxBytes;
        Files.createDirectories(directory);
        this.totalBytes = recount();
        log.info("用例输入缓存：{}，已有 {} KB，上限 {} MB", directory, totalBytes / 1024, maxBytes / 1024 / 1024);
    }

    /**
     * 把 v2 请求里的用例换成缓存文件：只带指纹的，缓存里有就记下文件（{@link ExecuteCaseRequest#getInputFile()}），
     * 没有就算缺；带了原文的，核对指纹以后存进缓存，也换成文件。没带指纹的照旧用原文。
     *
     * @return 缺的指纹（不重复，按出现的顺序），全都有时为空
     * @throws IllegalArgumentException 指纹格式不对，或者原文算出来的指纹和带来的不一样
     */
    public List<String> resolve(List<ExecuteCaseRequest> cases) throws IOException {
        Set<String> missing = new LinkedHashSet<>();
        if (cases == null) {
            return new ArrayList<>();
        }
        for (int index = 0; index < cases.size(); index++) {
            ExecuteCaseRequest executeCase = cases.get(index);
            if (executeCase == null || executeCase.getInputHash() == null) {
                continue;
            }
            String hash = executeCase.getInputHash();
            if (!HASH.matcher(hash).matches()) {
                throw new IllegalArgumentException("Case " + index + " has a malformed inputHash");
            }
            if (executeCase.getInput() != null) {
                executeCase.setInputFile(store(hash, executeCase.getInput()));
                executeCase.setInput(null);
                continue;
            }
            Path file = find(hash);
            if (file == null) {
                missing.add(hash);
            } else {
                executeCase.setInputFile(file);
            }
        }
        return new ArrayList<>(missing);
    }

    /**
     * 缓存里的文件，没有时为 null；找到时记下这次用到的时间（删的时候先删最久没用的）
     */
    Path find(String hash) {
        Path file = directory.resolve(hash);
        if (!Files.isRegularFile(file)) {
            return null;
        }
        touch(file);
        return file;
    }

    synchronized Path store(String hash, String input) throws IOException {
        byte[] bytes = input.getBytes(StandardCharsets.UTF_8);
        if (!hash.equals(sha256Hex(bytes))) {
            throw new IllegalArgumentException("inputHash does not match the input");
        }
        Path file = directory.resolve(hash);
        if (Files.isRegularFile(file)) {
            touch(file);
            return file;
        }
        Path temp = Files.createTempFile(directory, hash, TEMP_SUFFIX);
        try {
            Files.write(temp, bytes);
            Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE);
        } finally {
            Files.deleteIfExists(temp);
        }
        totalBytes += bytes.length;
        if (totalBytes > maxBytes) {
            evict(file);
        }
        return file;
    }

    /**
     * 按最后用到的时间删最旧的，删到上限的九成；刚存进来的这个不删
     */
    private void evict(Path keep) throws IOException {
        List<Path> files = cachedFiles();
        files.sort(Comparator.comparingLong(CaseInputCache::lastUsed));
        long total = 0L;
        for (Path file : files) {
            total += Files.size(file);
        }
        long target = maxBytes / 10 * 9;
        int removed = 0;
        for (Path file : files) {
            if (total <= target) {
                break;
            }
            if (file.equals(keep)) {
                continue;
            }
            long size = Files.size(file);
            if (Files.deleteIfExists(file)) {
                total -= size;
                removed++;
            }
        }
        totalBytes = total;
        log.info("用例输入缓存超过上限，删了 {} 个最久没用的，现在 {} KB", removed, total / 1024);
    }

    private long recount() throws IOException {
        long total = 0L;
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory, "*" + TEMP_SUFFIX)) {
            for (Path leftover : stream) {
                Files.deleteIfExists(leftover);
            }
        }
        for (Path file : cachedFiles()) {
            total += Files.size(file);
        }
        return total;
    }

    private List<Path> cachedFiles() throws IOException {
        List<Path> files = new ArrayList<>();
        try (DirectoryStream<Path> stream = Files.newDirectoryStream(directory)) {
            for (Path file : stream) {
                if (Files.isRegularFile(file) && HASH.matcher(file.getFileName().toString()).matches()) {
                    files.add(file);
                }
            }
        }
        return files;
    }

    private static void touch(Path file) {
        try {
            Files.setLastModifiedTime(file, FileTime.fromMillis(System.currentTimeMillis()));
        } catch (IOException e) {
            // 只影响删的先后
        }
    }

    private static long lastUsed(Path file) {
        try {
            return Files.getLastModifiedTime(file).toMillis();
        } catch (IOException e) {
            return 0L;
        }
    }

    public static String sha256Hex(byte[] bytes) {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("SHA-256");
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
        byte[] hash = digest.digest(bytes);
        StringBuilder hex = new StringBuilder(hash.length * 2);
        for (byte value : hash) {
            hex.append(Character.forDigit((value >> 4) & 0xF, 16)).append(Character.forDigit(value & 0xF, 16));
        }
        return hex.toString();
    }

    Path directory() {
        return directory;
    }
}
