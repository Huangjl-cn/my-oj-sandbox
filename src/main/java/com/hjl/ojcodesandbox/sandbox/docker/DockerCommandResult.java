package com.hjl.ojcodesandbox.sandbox.docker;

import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;

import java.nio.charset.StandardCharsets;

/**
 * 保存一次 Docker exec 命令的输出、墙钟耗时和结束状态。
 *
 * <p>标准输出存原始字节：runner 的输出最多十几 MB，按字节解析（见 RunnerOutputParser），不先转成字符串。
 */
@Getter
@AllArgsConstructor(access = AccessLevel.PACKAGE)
final class DockerCommandResult {

    private final Long exitCode;

    private final byte[] standardOutputBytes;

    private final String standardError;

    private final long timeMillis;

    private final boolean timedOut;

    private final boolean outputTruncated;

    DockerCommandResult(Long exitCode, String standardOutput, String standardError, long timeMillis,
                        boolean timedOut, boolean outputTruncated) {
        this(exitCode, standardOutput == null ? new byte[0] : standardOutput.getBytes(StandardCharsets.UTF_8),
                standardError, timeMillis, timedOut, outputTruncated);
    }

    /**
     * 标准输出转成字符串（编译器的输出这类小的内容用）
     */
    String getStandardOutput() {
        return new String(standardOutputBytes, StandardCharsets.UTF_8);
    }
}
