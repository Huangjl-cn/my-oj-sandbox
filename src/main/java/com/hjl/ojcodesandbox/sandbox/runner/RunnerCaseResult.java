package com.hjl.ojcodesandbox.sandbox.runner;

import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * oj-runner 跑完一个用例的结果：时间是 CPU 时间（用户态 + 内核态），内存是常驻内存峰值。
 */
@Getter
@AllArgsConstructor
public final class RunnerCaseResult {

    private final int index;

    private final RunnerCaseStatus status;

    private final int exitCode;

    /**
     * 终止进程的信号，正常退出时为 0
     */
    private final int signal;

    private final long cpuMillis;

    private final long wallMillis;

    private final long memoryKb;

    private final String standardOutput;

    private final String standardError;

    /**
     * 按 shell 的习惯折算的退出码：被信号终止时是 128 + 信号
     */
    public long shellExitCode() {
        return signal > 0 ? 128L + signal : exitCode;
    }
}
