package com.hjl.ojcodesandbox.sandbox.runner;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.Base64;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class RunnerOutputParserTest {

    static String line(int index, String status, int exitCode, int signal, long cpuMs, long memoryKb,
                       String stdout, String stderr) {
        return "{\"case\":" + index + ",\"status\":\"" + status + "\",\"exitCode\":" + exitCode
                + ",\"signal\":" + signal + ",\"cpuMs\":" + cpuMs + ",\"wallMs\":" + (cpuMs + 3)
                + ",\"memoryKb\":" + memoryKb + ",\"stdout\":\"" + base64(stdout)
                + "\",\"stderr\":\"" + base64(stderr) + "\"}";
    }

    static String base64(String text) {
        return Base64.getEncoder().encodeToString(text.getBytes(StandardCharsets.UTF_8));
    }

    @Test
    void decodesEveryCaseLineInOrder() {
        String output = line(0, "OK", 0, 0, 12, 3800, "  3\n", "")
                + "\n" + line(1, "RE", 0, 11, 5, 4000, "", "段错误 ✗") + "\n";

        List<RunnerCaseResult> results = RunnerOutputParser.parse(output);

        assertEquals(2, results.size());
        RunnerCaseResult first = results.get(0);
        assertEquals(0, first.getIndex());
        assertEquals(RunnerCaseStatus.OK, first.getStatus());
        assertEquals(12L, first.getCpuMillis());
        assertEquals(15L, first.getWallMillis());
        assertEquals(3800L, first.getMemoryKb());
        assertEquals("  3\n", first.getStandardOutput());
        RunnerCaseResult second = results.get(1);
        assertEquals(RunnerCaseStatus.RE, second.getStatus());
        assertEquals("段错误 ✗", second.getStandardError());
        assertEquals(139L, second.shellExitCode());
    }

    @Test
    void returnsNothingForEmptyOutputAndSkipsBlankLines() {
        assertTrue(RunnerOutputParser.parse(null).isEmpty());
        assertTrue(RunnerOutputParser.parse("").isEmpty());
        assertEquals(1, RunnerOutputParser.parse("\n" + line(0, "OK", 0, 0, 1, 1, "x", "") + "\n\n").size());
    }

    @Test
    void rejectsMalformedLinesAndUnknownStatuses() {
        assertThrows(IllegalArgumentException.class, () -> RunnerOutputParser.parse("not json"));
        assertThrows(IllegalArgumentException.class, () -> RunnerOutputParser.parse("{\"status\":\"OK\"}"));
        assertThrows(IllegalArgumentException.class,
                () -> RunnerOutputParser.parse(line(0, "WAT", 0, 0, 1, 1, "", "")));
    }
}
