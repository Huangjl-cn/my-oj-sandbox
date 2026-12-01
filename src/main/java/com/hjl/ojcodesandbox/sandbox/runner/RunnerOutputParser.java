package com.hjl.ojcodesandbox.sandbox.runner;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;

/**
 * 解析 oj-runner 的标准输出：每个用例一行 JSON，输出内容是 base64。
 */
public final class RunnerOutputParser {

    private static final ObjectMapper MAPPER = new ObjectMapper();

    private RunnerOutputParser() {
    }

    /**
     * @param text runner 的完整标准输出
     * @return 按用例顺序的结果；runner 中途停下（某个用例没通过）时比用例数少
     * @throws IllegalArgumentException 某一行不是合法的结果
     */
    public static List<RunnerCaseResult> parse(String text) {
        List<RunnerCaseResult> results = new ArrayList<>();
        if (text == null) {
            return results;
        }
        for (String line : text.split("\n")) {
            if (line.trim().isEmpty()) {
                continue;
            }
            results.add(parseLine(line));
        }
        return results;
    }

    private static RunnerCaseResult parseLine(String line) {
        JsonNode node;
        try {
            node = MAPPER.readTree(line);
        } catch (IOException e) {
            throw new IllegalArgumentException("Invalid runner output: " + abbreviate(line), e);
        }
        if (node == null || !node.isObject() || !node.has("case") || !node.has("status")) {
            throw new IllegalArgumentException("Invalid runner output: " + abbreviate(line));
        }
        RunnerCaseStatus status;
        try {
            status = RunnerCaseStatus.valueOf(node.get("status").asText());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown runner status: " + node.get("status").asText(), e);
        }
        return new RunnerCaseResult(
                node.get("case").asInt(),
                status,
                node.path("exitCode").asInt(),
                node.path("signal").asInt(),
                node.path("cpuMs").asLong(),
                node.path("wallMs").asLong(),
                node.path("memoryKb").asLong(),
                decode(node.path("stdout").asText("")),
                decode(node.path("stderr").asText(""))
        );
    }

    private static String decode(String base64) {
        return new String(Base64.getDecoder().decode(base64), StandardCharsets.UTF_8);
    }

    private static String abbreviate(String line) {
        return line.length() <= 200 ? line : line.substring(0, 200) + "...";
    }
}
