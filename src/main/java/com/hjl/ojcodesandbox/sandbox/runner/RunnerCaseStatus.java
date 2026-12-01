package com.hjl.ojcodesandbox.sandbox.runner;

/**
 * oj-runner 给每个用例的结论，和 runner/oj-runner.c 里输出的 status 一一对应。
 */
public enum RunnerCaseStatus {

    /**
     * 正常结束，退出码 0
     */
    OK,

    /**
     * 非零退出或被信号终止
     */
    RE,

    /**
     * 超过 CPU 时间或墙钟时间上限
     */
    TLE,

    /**
     * 容器内存用完，被内核 OOM 杀掉
     */
    MLE,

    /**
     * 标准输出超过上限
     */
    OLE,

    /**
     * 程序没能启动（原因在标准错误里）
     */
    SE
}
