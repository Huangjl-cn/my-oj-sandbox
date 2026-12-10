package com.hjl.ojcodesandbox.sandbox.docker;

import com.hjl.ojcodesandbox.model.ExecuteCodeRequest;
import com.hjl.ojcodesandbox.sandbox.language.DockerLanguageDefinition;
import com.hjl.ojcodesandbox.sandbox.language.DockerPythonCodeSandbox;
import com.hjl.ojcodesandbox.sandbox.result.SandboxExecutionResult;
import com.hjl.ojcodesandbox.sandbox.result.SandboxFailureType;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 不依赖 Docker 的部分：时间上限、runner 命令行、runner 输出到执行结果的转换。
 */
class DockerExecutionEngineTest {

    private static final DockerLanguageDefinition PYTHON = DockerPythonCodeSandbox.definition();

    private static String line(int index, String status, int exitCode, int signal, long cpuMs, long wallMs,
                               long memoryKb, String stdout, String stderr) {
        return "{\"case\":" + index + ",\"status\":\"" + status + "\",\"exitCode\":" + exitCode
                + ",\"signal\":" + signal + ",\"cpuMs\":" + cpuMs + ",\"wallMs\":" + wallMs
                + ",\"memoryKb\":" + memoryKb + ",\"stdout\":\"" + base64(stdout)
                + "\",\"stderr\":\"" + base64(stderr) + "\"}\n";
    }

    private static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    private static DockerCommandResult runner(String stdout) {
        return new DockerCommandResult(0L, stdout, "", 40L, false, false);
    }

    private static SandboxExecutionResult convert(DockerCommandResult runnerResult, int caseCount) {
        return DockerExecutionEngine.toExecutionResult(runnerResult, caseCount, 1000L, 3000L, 256L * 1024L, PYTHON);
    }

    @Test
    void usesTheRequestedTimeLimitWithinBounds() {
        assertEquals(DockerExecutionEngine.DEFAULT_TIME_LIMIT_MILLIS,
                DockerExecutionEngine.timeLimitOf(new ExecuteCodeRequest()));
        assertEquals(1500L, DockerExecutionEngine.timeLimitOf(ExecuteCodeRequest.builder().timeLimit(1500L).build()));
        assertEquals(DockerExecutionEngine.MAX_TIME_LIMIT_MILLIS,
                DockerExecutionEngine.timeLimitOf(ExecuteCodeRequest.builder().timeLimit(60_000L).build()));
        assertEquals(3000L, DockerExecutionEngine.wallLimitOf(1000L));
    }

    @Test
    void usesTheRequestedMemoryLimitWithinBounds() {
        assertEquals(256L * 1024L, DockerExecutionEngine.memoryLimitOf(new ExecuteCodeRequest()));
        assertEquals(256L * 1024L, DockerExecutionEngine.memoryLimitOf(ExecuteCodeRequest.builder().memoryLimit(0L).build()));
        assertEquals(100L * 1024L,
                DockerExecutionEngine.memoryLimitOf(ExecuteCodeRequest.builder().memoryLimit(100L * 1024L).build()));
        assertEquals(DockerExecutionEngine.MAX_MEMORY_LIMIT_KB,
                DockerExecutionEngine.memoryLimitOf(ExecuteCodeRequest.builder().memoryLimit(1024L * 1024L).build()));
        assertEquals(DockerExecutionEngine.MIN_MEMORY_LIMIT_KB,
                DockerExecutionEngine.memoryLimitOf(ExecuteCodeRequest.builder().memoryLimit(1024L).build()));
    }

    @Test
    void namesTheRunContainersMemoryLimitWhenTheProgramIsKilled() {
        SandboxExecutionResult result = DockerExecutionEngine.toExecutionResult(
                runner(line(0, "MLE", 0, 9, 200, 210, 98000, "", "")), 1, 1000L, 3000L, 96L * 1024L, PYTHON);

        assertTrue(result.getDiagnostic().startsWith("Memory Limit Exceeded\nKilled after using up the 96 MB memory limit"),
                result.getDiagnostic());
    }

    @Test
    void buildsTheRunnerCommandAroundTheLanguageRunCommand() {
        List<String> command = Arrays.asList(DockerExecutionEngine.runnerCommand(PYTHON, 3, 1000L, 3000L));

        assertEquals("/oj-runner", command.get(0));
        assertEquals("3", command.get(command.indexOf("--cases") + 1));
        assertEquals("1000", command.get(command.indexOf("--cpu-ms") + 1));
        assertEquals("3000", command.get(command.indexOf("--wall-ms") + 1));
        assertEquals("65534", command.get(command.indexOf("--uid") + 1));
        assertTrue(command.contains("--kill-all"));
        assertEquals(Arrays.asList("--", "python", "main.py"),
                command.subList(command.size() - 3, command.size()));
    }

    @Test
    void reportsTheSlowestCaseAndLargestMemoryWhenAllPass() {
        SandboxExecutionResult result = convert(runner(
                line(0, "OK", 0, 0, 30, 35, 9000, "3", "")
                        + line(1, "OK", 0, 0, 80, 90, 7000, "7\n", "")), 2);

        assertEquals(SandboxFailureType.NONE, result.getFailureType());
        assertEquals(Arrays.asList("3", "7\n"), result.getOutputList());
        assertEquals(80L, result.getMaxTimeMillis());
        assertEquals(9000L, result.getMaxMemoryKb());
    }

    @Test
    void turnsLimitsIntoTheirOwnVerdictsOnTheFirstLine() {
        SandboxExecutionResult cpu = convert(runner(
                line(0, "OK", 0, 0, 10, 12, 100, "ok", "")
                        + line(1, "TLE", 0, 9, 1010, 1020, 100, "", "")), 3);
        assertEquals(SandboxFailureType.RUNTIME_ERROR, cpu.getFailureType());
        assertTrue(cpu.getDiagnostic().startsWith("Time Limit Exceeded\nCPU time exceeded 1000 ms"));
        assertEquals(Arrays.asList("ok", ""), cpu.getOutputList());
        assertEquals(1010L, cpu.getMaxTimeMillis());

        SandboxExecutionResult sleeping = convert(runner(line(0, "TLE", 0, 9, 20, 3005, 100, "", "")), 1);
        assertTrue(sleeping.getDiagnostic().startsWith("Time Limit Exceeded\nWall time exceeded 3000 ms"));

        SandboxExecutionResult memory = convert(runner(line(0, "MLE", 0, 9, 200, 210, 524000, "", "")), 1);
        assertTrue(memory.getDiagnostic().startsWith("Memory Limit Exceeded"));
        assertEquals(524000L, memory.getMaxMemoryKb());

        SandboxExecutionResult output = convert(runner(line(0, "OLE", 0, 9, 50, 60, 100, "xxx", "")), 1);
        assertTrue(output.getDiagnostic().startsWith("Output Limit Exceeded"));
    }

    @Test
    void explainsRuntimeErrorsFromStandardErrorOrTheSignal() {
        SandboxExecutionResult traceback = convert(runner(line(0, "RE", 1, 0, 20, 25, 100, "",
                "Traceback (most recent call last):\n  File \"/app/main.py\", line 1\nRuntimeError: boom\n")), 1);
        assertEquals(SandboxFailureType.RUNTIME_ERROR, traceback.getFailureType());
        assertTrue(traceback.getDiagnostic().startsWith("Runtime Error\n"));
        assertTrue(traceback.getDiagnostic().contains("RuntimeError: boom"));

        SandboxExecutionResult segfault = convert(runner(line(0, "RE", 0, 11, 5, 6, 100, "", "")), 1);
        assertEquals("Runtime Error\nSegmentation fault (exit 139)", segfault.getDiagnostic());
    }

    @Test
    void treatsRunnerProblemsAsSystemErrors() {
        SandboxExecutionResult cannotStart = convert(runner(
                line(0, "SE", 127, 0, 0, 1, 0, "", "cannot run python: No such file or directory")), 1);
        assertEquals(SandboxFailureType.SYSTEM_ERROR, cannotStart.getFailureType());
        assertTrue(cannotStart.getDiagnostic().contains("cannot run python"));

        SandboxExecutionResult crashed = convert(new DockerCommandResult(2L, "", "oj-runner: bad option",
                5L, false, false), 1);
        assertEquals(SandboxFailureType.SYSTEM_ERROR, crashed.getFailureType());
        assertTrue(crashed.getDiagnostic().contains("bad option"));

        SandboxExecutionResult stoppedEarly = convert(runner(line(0, "OK", 0, 0, 1, 2, 100, "1", "")), 2);
        assertEquals(SandboxFailureType.SYSTEM_ERROR, stoppedEarly.getFailureType());

        SandboxExecutionResult hung = convert(new DockerCommandResult(null, "", "", 9000L, true, false), 1);
        assertEquals(SandboxFailureType.SYSTEM_ERROR, hung.getFailureType());

        SandboxExecutionResult garbage = convert(runner("not json\n"), 1);
        assertEquals(SandboxFailureType.SYSTEM_ERROR, garbage.getFailureType());
        assertEquals(Collections.emptyList(), garbage.getOutputList());
    }
}
