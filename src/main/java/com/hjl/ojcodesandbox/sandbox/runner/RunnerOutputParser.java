package com.hjl.ojcodesandbox.sandbox.runner;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;

/**
 * 解析 oj-runner 的标准输出：每个用例一行 JSON，输出内容是 base64。
 *
 * <p>直接在字节上按行切开、流式解析，base64 直接解成字节：输出最多十几 MB，
 * 先转成一个大字符串、再拆成每行的字符串、再取出 base64 字符串，Java 8 里每份都是字节数的两倍。
 */
public final class RunnerOutputParser {

    private static final JsonFactory FACTORY = new JsonFactory();

    private RunnerOutputParser() {
    }

    /**
     * @param text runner 的完整标准输出
     * @return 按用例顺序的结果；runner 中途停下（某个用例没通过）时比用例数少
     * @throws IllegalArgumentException 某一行不是合法的结果
     */
    public static List<RunnerCaseResult> parse(String text) {
        return text == null ? new ArrayList<>() : parse(text.getBytes(StandardCharsets.UTF_8));
    }

    /**
     * @param output runner 的完整标准输出（UTF-8）
     * @return 按用例顺序的结果；runner 中途停下（某个用例没通过）时比用例数少
     * @throws IllegalArgumentException 某一行不是合法的结果
     */
    public static List<RunnerCaseResult> parse(byte[] output) {
        List<RunnerCaseResult> results = new ArrayList<>();
        if (output == null) {
            return results;
        }
        int start = 0;
        while (start < output.length) {
            int end = start;
            while (end < output.length && output[end] != '\n') {
                end++;
            }
            if (!isBlank(output, start, end)) {
                results.add(parseLine(output, start, end - start));
            }
            start = end + 1;
        }
        return results;
    }

    private static RunnerCaseResult parseLine(byte[] output, int offset, int length) {
        Integer caseIndex = null;
        RunnerCaseStatus status = null;
        int exitCode = 0;
        int signal = 0;
        long cpuMs = 0L;
        long wallMs = 0L;
        long memoryKb = 0L;
        String stdout = "";
        String stderr = "";
        try (JsonParser parser = FACTORY.createParser(output, offset, length)) {
            if (parser.nextToken() != JsonToken.START_OBJECT) {
                throw invalid(output, offset, length, null);
            }
            while (parser.nextToken() == JsonToken.FIELD_NAME) {
                String field = parser.getCurrentName();
                JsonToken value = parser.nextToken();
                switch (field) {
                    case "case":
                        caseIndex = parser.getValueAsInt();
                        break;
                    case "status":
                        status = statusOf(parser.getValueAsString());
                        break;
                    case "exitCode":
                        exitCode = parser.getValueAsInt();
                        break;
                    case "signal":
                        signal = parser.getValueAsInt();
                        break;
                    case "cpuMs":
                        cpuMs = parser.getValueAsLong();
                        break;
                    case "wallMs":
                        wallMs = parser.getValueAsLong();
                        break;
                    case "memoryKb":
                        memoryKb = parser.getValueAsLong();
                        break;
                    case "stdout":
                        stdout = decode(parser, value);
                        break;
                    case "stderr":
                        stderr = decode(parser, value);
                        break;
                    default:
                        parser.skipChildren();
                }
            }
            if (parser.currentToken() != JsonToken.END_OBJECT) {
                throw invalid(output, offset, length, null);
            }
        } catch (IOException e) {
            throw invalid(output, offset, length, e);
        }
        if (caseIndex == null || status == null) {
            throw invalid(output, offset, length, null);
        }
        return new RunnerCaseResult(caseIndex, status, exitCode, signal, cpuMs, wallMs, memoryKb, stdout, stderr);
    }

    private static RunnerCaseStatus statusOf(String value) {
        try {
            return RunnerCaseStatus.valueOf(String.valueOf(value));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("Unknown runner status: " + value, e);
        }
    }

    private static String decode(JsonParser parser, JsonToken value) throws IOException {
        if (value != JsonToken.VALUE_STRING) {
            parser.skipChildren();
            return "";
        }
        return new String(parser.getBinaryValue(), StandardCharsets.UTF_8);
    }

    private static boolean isBlank(byte[] output, int start, int end) {
        for (int i = start; i < end; i++) {
            if ((output[i] & 0xFF) > ' ') {
                return false;
            }
        }
        return true;
    }

    private static IllegalArgumentException invalid(byte[] output, int offset, int length, Exception cause) {
        String line = new String(output, offset, Math.min(length, 400), StandardCharsets.UTF_8);
        String shown = line.length() <= 200 ? line : line.substring(0, 200) + "...";
        return new IllegalArgumentException("Invalid runner output: " + shown, cause);
    }
}
