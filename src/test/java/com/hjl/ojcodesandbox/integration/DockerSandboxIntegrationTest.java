package com.hjl.ojcodesandbox.integration;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.core.DockerClientBuilder;
import com.hjl.ojcodesandbox.model.*;
import com.hjl.ojcodesandbox.sandbox.docker.DockerExecutionEngine;
import com.hjl.ojcodesandbox.sandbox.language.DockerCppCodeSandbox;
import com.hjl.ojcodesandbox.sandbox.language.DockerJavaCodeSandbox;
import com.hjl.ojcodesandbox.sandbox.language.DockerLanguageDefinition;
import com.hjl.ojcodesandbox.sandbox.language.DockerPythonCodeSandbox;
import com.hjl.ojcodesandbox.sandbox.result.SandboxExecutionResult;
import com.hjl.ojcodesandbox.sandbox.result.SandboxFailureType;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.*;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

/**
 * 在 Linux Docker 环境中验证五种语言的真实执行：多数用例经 HTTP 接口调用，少数直接调用执行引擎。
 * 默认跳过，需要可用的 Docker 和全部语言镜像，运行方式：RUN_DOCKER_TESTS=true mvn test -Dtest=DockerSandboxIntegrationTest。
 * 鉴权在本测试中关闭，验签行为由 SandboxAuthFilterTest 覆盖。
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@ActiveProfiles("dev")
@EnabledIfEnvironmentVariable(named = "RUN_DOCKER_TESTS", matches = "true")
@TestPropertySource(properties = "codesandbox.auth.enabled=false")
class DockerSandboxIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;

    @Autowired
    private DockerExecutionEngine executionEngine;

    @Autowired
    private ObjectMapper objectMapper;

    private static ExecuteCaseRequest executeCase(String... args) {
        return ExecuteCaseRequest.builder()
                .args(Arrays.asList(args))
                .build();
    }

    private static ExecuteCaseRequest inputCase(String input) {
        return ExecuteCaseRequest.builder()
                .input(input)
                .build();
    }

    /**
     * 提供五种语言从标准输入读两行整数、输出和的程序。
     *
     * @return 成功程序参数
     */
    private static Stream<Arguments> successfulPrograms() {
        return Stream.of(
                Arguments.of("java", "import java.io.*;\n"
                        + "public class Main { public static void main(String[] args) throws IOException { "
                        + "BufferedReader in = new BufferedReader(new InputStreamReader(System.in)); "
                        + "int a = Integer.parseInt(in.readLine().trim()); int b = Integer.parseInt(in.readLine().trim()); "
                        + "System.out.print(a + b); } }"),
                Arguments.of("cpp", "#include <iostream>\n"
                        + "int main() { int a, b; std::cin >> a >> b; std::cout << a + b; }"),
                Arguments.of("go", "package main\nimport (\n\"bufio\"\n\"fmt\"\n\"os\"\n)\n"
                        + "func main() { in := bufio.NewReader(os.Stdin); var a, b int; fmt.Fscan(in, &a, &b); "
                        + "fmt.Print(a + b) }"),
                Arguments.of("python", "a = int(input())\nb = int(input())\nprint(a + b, end='')"),
                Arguments.of("javascript", "const lines = require('fs').readFileSync(0, 'utf8').split('\\n');\n"
                        + "process.stdout.write(String(Number(lines[0]) + Number(lines[1])));")
        );
    }

    /**
     * 提供 Java Gson 和 C++ nlohmann/json 验收程序。
     *
     * @return JSON 依赖验收程序参数
     */
    private static Stream<Arguments> jsonDependencyPrograms() {
        String javaCode = "import com.google.gson.Gson;\n"
                + "public class Main {\n"
                + "    public static void main(String[] args) {\n"
                + "        Gson gson = new Gson();\n"
                + "        switch (args[0]) {\n"
                + "            case \"intArray\":\n"
                + "                System.out.print(gson.toJson(gson.fromJson(args[1], int[].class)));\n"
                + "                break;\n"
                + "            case \"intMatrix\":\n"
                + "                System.out.print(gson.toJson(gson.fromJson(args[1], int[][].class)));\n"
                + "                break;\n"
                + "            case \"stringArray\":\n"
                + "                System.out.print(gson.toJson(gson.fromJson(args[1], String[].class)));\n"
                + "                break;\n"
                + "            case \"string\":\n"
                + "                System.out.print(gson.toJson(gson.fromJson(args[1], String.class)));\n"
                + "                break;\n"
                + "            default:\n"
                + "                throw new IllegalArgumentException(args[0]);\n"
                + "        }\n"
                + "    }\n"
                + "}";
        String cppCode = "#include <iostream>\n"
                + "#include <string>\n"
                + "#include <vector>\n"
                + "#include <nlohmann/json.hpp>\n"
                + "int main(int argc, char* argv[]) {\n"
                + "    std::string type = argv[1];\n"
                + "    auto input = nlohmann::json::parse(argv[2]);\n"
                + "    if (type == \"intArray\") {\n"
                + "        std::cout << nlohmann::json(input.get<std::vector<int>>()).dump();\n"
                + "    } else if (type == \"intMatrix\") {\n"
                + "        std::cout << nlohmann::json(input.get<std::vector<std::vector<int>>>()).dump();\n"
                + "    } else if (type == \"stringArray\") {\n"
                + "        std::cout << nlohmann::json(input.get<std::vector<std::string>>()).dump();\n"
                + "    } else if (type == \"string\") {\n"
                + "        std::cout << nlohmann::json(input.get<std::string>()).dump();\n"
                + "    } else {\n"
                + "        return 2;\n"
                + "    }\n"
                + "}";
        return Stream.of(
                Arguments.of("java", javaCode),
                Arguments.of("cpp", cppCode)
        );
    }

    /**
     * 提供 Go、Python 和 JavaScript 标准 JSON 验收程序。
     *
     * @return 标准 JSON 验收程序参数
     */
    private static Stream<Arguments> standardJsonPrograms() {
        String goCode = "package main\n"
                + "import (\n"
                + "    \"encoding/json\"\n"
                + "    \"fmt\"\n"
                + "    \"os\"\n"
                + ")\n"
                + "func main() {\n"
                + "    var value interface{}\n"
                + "    if err := json.Unmarshal([]byte(os.Args[2]), &value); err != nil {\n"
                + "        panic(err)\n"
                + "    }\n"
                + "    output, err := json.Marshal(value)\n"
                + "    if err != nil {\n"
                + "        panic(err)\n"
                + "    }\n"
                + "    fmt.Print(string(output))\n"
                + "}";
        String pythonCode = "import json, sys\n"
                + "value = json.loads(sys.argv[2])\n"
                + "sys.stdout.write(json.dumps(value, ensure_ascii=False, separators=(',', ':')))";
        String javascriptCode = "const value = JSON.parse(process.argv[3]);\n"
                + "process.stdout.write(JSON.stringify(value));";
        return Stream.of(
                Arguments.of("go", goCode),
                Arguments.of("python", pythonCode),
                Arguments.of("javascript", javascriptCode)
        );
    }

    /**
     * 提供五种语言的编译错误程序。
     *
     * @return 编译错误程序参数
     */
    private static Stream<Arguments> compileErrorPrograms() {
        return Stream.of(
                Arguments.of("java", "public class Main { public static void main(String[] args) { int value = } }",
                        "Main.java"),
                Arguments.of("cpp", "int main() { return }", "main.cpp"),
                Arguments.of("go", "package main\nfunc main( {", "main.go"),
                Arguments.of("python", "def main(:\n    pass", "main.py"),
                Arguments.of("javascript", "const value = ;", "main.js")
        );
    }

    /**
     * 提供五种语言的运行错误程序。
     *
     * @return 运行错误程序参数
     */
    private static Stream<Arguments> runtimeErrorPrograms() {
        return Stream.of(
                Arguments.of("java", "public class Main { public static void main(String[] args) { "
                        + "throw new RuntimeException(\"boom\"); } }"),
                Arguments.of("cpp", "int main() { return 7; }"),
                Arguments.of("go", "package main\nfunc main() { panic(\"boom\") }"),
                Arguments.of("python", "raise RuntimeError('boom')"),
                Arguments.of("javascript", "throw new Error('boom');")
        );
    }

    /**
     * 验证五种语言均能按输入顺序返回真实运行输出。
     *
     * @param language 请求语言
     * @param code     可执行源代码
     */
    @ParameterizedTest(name = "{0} executes successfully")
    @MethodSource("successfulPrograms")
    void executesEverySupportedLanguage(String language, String code) {
        ExecuteCodeResponse response = execute(language, code, Arrays.asList(
                inputCase("1\n2\n"),
                inputCase("3\n4\n")
        ));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus());
        assertEquals(Arrays.asList("3", "7"), response.getOutputList());
        assertNotNull(response.getJudgeInfo());
        assertTrue(response.getJudgeInfo().getMemory() >= 0L);
        assertTrue(response.getJudgeInfo().getTime() >= 0L);
    }

    /**
     * v2 接口：只带指纹时缓存里没有就回 409，带上原文跑一次以后，只带指纹也能跑，结果一样。
     * 输入里带一行随机内容，不会碰上前面跑过的缓存
     */
    @Test
    void v2RunsCachedInputsOnceTheyWereSent() throws IOException {
        String input = "5\n6\n" + java.util.UUID.randomUUID() + "\n";
        String hash = com.hjl.ojcodesandbox.sandbox.cache.CaseInputCache.sha256Hex(
                input.getBytes(java.nio.charset.StandardCharsets.UTF_8));
        String code = "a = int(input())\nb = int(input())\nprint(a + b, end='')";
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        ResponseEntity<String> missing = restTemplate.postForEntity("/v2/executeCode", new HttpEntity<>(
                v2Request(code, ExecuteCaseRequest.builder().inputHash(hash).build()), headers), String.class);
        assertEquals(HttpStatus.CONFLICT, missing.getStatusCode(), "Response body: " + missing.getBody());
        assertEquals(hash, objectMapper.readTree(missing.getBody()).get("missing").get(0).asText());

        ResponseEntity<String> sent = restTemplate.postForEntity("/v2/executeCode", new HttpEntity<>(
                v2Request(code, ExecuteCaseRequest.builder().input(input).inputHash(hash).build()), headers), String.class);
        assertEquals(HttpStatus.OK, sent.getStatusCode(), "Response body: " + sent.getBody());
        assertEquals("11", objectMapper.readValue(sent.getBody(), ExecuteCodeResponse.class).getOutputList().get(0));

        ResponseEntity<String> cached = restTemplate.postForEntity("/v2/executeCode", new HttpEntity<>(
                v2Request(code, ExecuteCaseRequest.builder().inputHash(hash).build()), headers), String.class);
        assertEquals(HttpStatus.OK, cached.getStatusCode(), "Response body: " + cached.getBody());
        assertEquals("11", objectMapper.readValue(cached.getBody(), ExecuteCodeResponse.class).getOutputList().get(0));
    }

    private static ExecuteCodeRequest v2Request(String code, ExecuteCaseRequest executeCase) {
        return ExecuteCodeRequest.builder()
                .language("python")
                .code(code)
                .cases(Collections.singletonList(executeCase))
                .build();
    }

    /**
     * 验证每种语言执行完都删掉了自己的工作目录：编译容器里以 root 写出的目录（例如 Python 的 __pycache__），
     * 沙箱服务的账号删不掉，会一直留在 tmpCode 下。
     */
    @Test
    void leavesNoWorkingDirectoryBehind() throws IOException {
        Path root = Paths.get(System.getProperty("user.dir"), "tmpCode");
        Set<String> before = listNames(root);

        successfulPrograms().forEach(program -> {
            Object[] arguments = program.get();
            ExecuteCodeResponse response = execute((String) arguments[0], (String) arguments[1],
                    Collections.singletonList(inputCase("1\n2\n")));
            assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus(), (String) arguments[0]);
        });

        Set<String> after = listNames(root);
        after.removeAll(before);
        assertTrue(after.isEmpty(), "working directories left behind: " + after);
    }

    private static Set<String> listNames(Path directory) throws IOException {
        Set<String> names = new HashSet<>();
        if (!Files.isDirectory(directory)) {
            return names;
        }
        try (Stream<Path> children = Files.list(directory)) {
            children.forEach(child -> names.add(child.getFileName().toString()));
        }
        return names;
    }

    /**
     * 验证 Java 和 C++ 镜像内置的 JSON 依赖可解析并序列化常用 OJ 类型。
     *
     * @param language 请求语言
     * @param code     使用镜像 JSON 依赖的源代码
     */
    @ParameterizedTest(name = "{0} supports bundled JSON types")
    @MethodSource("jsonDependencyPrograms")
    void supportsBundledJsonDependencies(String language, String code) {
        ExecuteCodeResponse response = execute(language, code, Arrays.asList(
                executeCase("intArray", "[1,2,3]"),
                executeCase("intMatrix", "[[1,2],[3,4]]"),
                executeCase("stringArray", "[\"hello world\",\"\"]"),
                executeCase("string", "\"hello world\"")
        ));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus());
        assertEquals(Arrays.asList(
                "[1,2,3]",
                "[[1,2],[3,4]]",
                "[\"hello world\",\"\"]",
                "\"hello world\""
        ), response.getOutputList());
    }

    /**
     * 验证 Go、Python 和 JavaScript 镜像自带的 JSON 能力可处理常用 OJ 类型。
     *
     * @param language 请求语言
     * @param code     使用语言标准 JSON 能力的源代码
     */
    @ParameterizedTest(name = "{0} supports standard JSON types")
    @MethodSource("standardJsonPrograms")
    void supportsStandardJsonLibraries(String language, String code) {
        ExecuteCodeResponse response = execute(language, code, Arrays.asList(
                executeCase("intArray", "[1,2,3]"),
                executeCase("intMatrix", "[[1,2],[3,4]]"),
                executeCase("stringArray", "[\"hello world\",\"\"]"),
                executeCase("string", "\"hello world\"")
        ));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus(),
                response.getJudgeInfo() == null ? "missing judgeInfo" : response.getJudgeInfo().getMessage());
        assertEquals(Arrays.asList(
                "[1,2,3]",
                "[[1,2],[3,4]]",
                "[\"hello world\",\"\"]",
                "\"hello world\""
        ), response.getOutputList());
    }

    /**
     * 验证 C++ 镜像里的判题读写库：各种类型读进来再原样写出去，输出和 nlohmann/json 的格式一字不差。
     * 代码里没有 include 任何标准库头文件，靠编译命令强制带上的 bits/stdc++.h。
     */
    @Test
    void cppIoLibraryRoundTripsEveryShape() {
        String code = "#include <oj/io.hpp>\n"
                + "#include <oj/list.hpp>\n"
                + "#include <oj/tree.hpp>\n"
                + "template <class T> void echo() {\n"
                + "    oj::write(oj::read<T>());\n"
                + "    std::cout << '\\n';\n"
                + "}\n"
                + "int main() {\n"
                + "    echo<int>();\n"
                + "    echo<long long>();\n"
                + "    echo<double>();\n"
                + "    echo<bool>();\n"
                + "    echo<std::string>();\n"
                + "    echo<char>();\n"
                + "    echo<std::vector<int>>();\n"
                + "    echo<std::vector<std::vector<int>>>();\n"
                + "    echo<std::vector<std::string>>();\n"
                + "    echo<std::vector<long long>>();\n"
                + "    echo<std::vector<double>>();\n"
                + "    echo<std::vector<bool>>();\n"
                + "    echo<std::vector<std::vector<char>>>();\n"
                + "    echo<std::vector<std::vector<std::vector<int>>>>();\n"
                + "    echo<std::vector<std::optional<int>>>();\n"
                + "    echo<std::map<std::string, std::vector<int>>>();\n"
                + "    echo<ListNode*>();\n"
                + "    echo<TreeNode*>();\n"
                + "}\n";
        String input = String.join("\n",
                "-2147483648",
                "9007199254740993",
                "0.1",
                "true",
                "\"中文 \\\"引号\\\" \\\\ tab\\t\"",
                "\"x\"",
                "[1,2,3]",
                "[[1,2],[3,4]]",
                "[\"a\",\"b c\"]",
                "[9223372036854775807,-9223372036854775808]",
                "[1.5,-0.25,3.0,1e-07]",
                "[true,false,true]",
                "[[\"A\",\"B\"],[\"C\",\"D\"]]",
                "[[[1],[2,3]],[]]",
                "[1,null,3]",
                "{\"a\":[1,2],\"b\":[]}",
                "[1,2,3]",
                "[1,null,2,3]") + "\n";

        ExecuteCodeResponse response = execute("cpp", code, Collections.singletonList(inputCase(input)));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus(),
                response.getJudgeInfo() == null ? "missing judgeInfo" : response.getJudgeInfo().getMessage());
        assertEquals(Collections.singletonList(input), response.getOutputList());
    }

    /**
     * 提供五种语言读一个链表、一个二叉树再原样写出去的程序（用镜像里的判题读写库）。
     *
     * @return 链表、二叉树读写程序参数
     */
    private static Stream<Arguments> listAndTreePrograms() {
        String cpp = "#include <oj/list.hpp>\n"
                + "#include <oj/tree.hpp>\n"
                + "using namespace std;\n"
                + "int main() {\n"
                + "    ListNode* head = oj::read<ListNode*>();\n"
                + "    TreeNode* root = oj::read<TreeNode*>();\n"
                + "    oj::write(head);\n"
                + "    cout << '\\n';\n"
                + "    oj::write(root);\n"
                + "}\n";
        String java = "import com.google.gson.Gson;\n"
                + "import java.io.*;\n"
                + "import oj.io.*;\n"
                + "public class Main { public static void main(String[] args) throws IOException {\n"
                + "    Gson json = Json.gson();\n"
                + "    BufferedReader in = new BufferedReader(new InputStreamReader(System.in));\n"
                + "    ListNode head = json.fromJson(in.readLine(), ListNode.class);\n"
                + "    TreeNode root = json.fromJson(in.readLine(), TreeNode.class);\n"
                + "    System.out.print(json.toJson(head, ListNode.class) + \"\\n\" + json.toJson(root, TreeNode.class));\n"
                + "} }\n";
        String python = "import json\n"
                + "from oj import ListNode, TreeNode\n"
                + "head = ListNode.from_list(json.loads(input()))\n"
                + "root = TreeNode.from_list(json.loads(input()))\n"
                + "print(json.dumps(ListNode.to_list(head), separators=(',', ':')) + '\\n'"
                + " + json.dumps(TreeNode.to_list(root), separators=(',', ':')), end='')\n";
        String javascript = "const { ListNode, TreeNode } = require(\"oj\");\n"
                + "const lines = require(\"fs\").readFileSync(0, \"utf8\").split(\"\\n\");\n"
                + "const head = ListNode.fromArray(JSON.parse(lines[0]));\n"
                + "const root = TreeNode.fromArray(JSON.parse(lines[1]));\n"
                + "process.stdout.write(JSON.stringify(ListNode.toArray(head)) + \"\\n\""
                + " + JSON.stringify(TreeNode.toArray(root)));\n";
        String go = "package main\n"
                + "import (\n\"bufio\"\n\"fmt\"\n\"oj\"\n\"os\"\n)\n"
                + "type ListNode = oj.ListNode\n"
                + "type TreeNode = oj.TreeNode\n"
                + "func main() {\n"
                + "    in := bufio.NewReader(os.Stdin)\n"
                + "    a, _ := in.ReadBytes('\\n')\n"
                + "    b, _ := in.ReadBytes('\\n')\n"
                + "    var head *ListNode\n"
                + "    var root *TreeNode\n"
                + "    _ = oj.UnmarshalList(a, &head)\n"
                + "    _ = oj.UnmarshalTree(b, &root)\n"
                + "    x, _ := oj.MarshalList(head)\n"
                + "    y, _ := oj.MarshalTree(root)\n"
                + "    fmt.Print(string(x) + \"\\n\" + string(y))\n"
                + "}\n";
        return Stream.of(
                Arguments.of("cpp", cpp),
                Arguments.of("java", java),
                Arguments.of("python", python),
                Arguments.of("javascript", javascript),
                Arguments.of("go", go)
        );
    }

    /**
     * 验证五种语言的判题读写库读写链表、二叉树的结果一致：空的、一个节点、带 null 的树；
     * 用例里树末尾多写的 null 输出时省略。
     *
     * @param language 请求语言
     * @param code     读写链表、二叉树的源代码
     */
    @ParameterizedTest(name = "{0} reads and writes lists and trees")
    @MethodSource("listAndTreePrograms")
    void readsAndWritesListsAndTrees(String language, String code) {
        ExecuteCodeResponse response = execute(language, code, Arrays.asList(
                inputCase("[1,2,3]\n[1,null,2,3]\n"),
                inputCase("[]\n[]\n"),
                inputCase("[7]\n[1,2,3,4,null,null,5,null,null,null,6]\n"),
                inputCase("[1]\n[1,null,2,null,null]\n")
        ));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus(),
                response.getJudgeInfo() == null ? "missing judgeInfo" : response.getJudgeInfo().getMessage());
        assertEquals(Arrays.asList(
                "[1,2,3]\n[1,null,2,3]",
                "[]\n[]",
                "[7]\n[1,2,3,4,null,null,5,null,null,null,6]",
                "[1]\n[1,null,2]"
        ), response.getOutputList());
    }

    /**
     * 验证程序返回带环的链表时报运行错误，而不是一直输出到超时。
     */
    @Test
    void reportsListsWithCycles() {
        String code = "#include <oj/list.hpp>\n"
                + "int main() { ListNode* a = new ListNode(1); a->next = a; oj::write(a); }\n";

        ExecuteCodeResponse response = execute("cpp", code, Collections.singletonList(inputCase("")));

        assertEquals(ExecuteStatusEnum.RUNTIME_ERROR.getValue(), response.getStatus());
        assertTrue(response.getJudgeInfo().getMessage().contains("cycle"), response.getJudgeInfo().getMessage());
    }

    /**
     * 验证 C++ 可以不写 include，也可以在任何位置 include bits/stdc++.h（都走预编译头）；
     * 预编译头用不上时 -Werror=invalid-pch 会让编译失败。
     */
    @Test
    void cppUsesThePrecompiledStandardLibraryWhereverItIsIncluded() {
        String[] programs = {
                "int main() { std::vector<int> v{3, 1, 2}; std::sort(v.begin(), v.end()); std::cout << v[0]; }",
                "#include <iostream>\n#include <bits/stdc++.h>\nusing namespace std;\n"
                        + "int main() { vector<int> v{3, 1, 2}; sort(v.begin(), v.end()); cout << v[0]; }",
        };
        DockerLanguageDefinition cpp = DockerCppCodeSandbox.definition();
        List<String> compile = new ArrayList<>(Arrays.asList(cpp.getCompileCommand()));
        compile.add(1, "-Winvalid-pch");
        compile.add(2, "-Werror=invalid-pch");
        DockerLanguageDefinition strict = new DockerLanguageDefinition(QuestionSubmitLanguageEnum.CPLUSPLUS,
                cpp.getImage(), cpp.getSourceFileName(), compile.toArray(new String[0]),
                cpp.getRunCommand(Collections.emptyList()), null);
        for (String code : programs) {
            SandboxExecutionResult result = executionEngine.execute(ExecuteCodeRequest.builder()
                    .code(code)
                    .language("cpp")
                    .cases(Collections.singletonList(inputCase("")))
                    .build(), strict);

            assertEquals(SandboxFailureType.NONE, result.getFailureType(), result.getDiagnostic());
            assertEquals(Collections.singletonList("1"), result.getOutputList());
        }
    }

    /**
     * 验证 Java 镜像里的 AOT 缓存和沙箱的编译、运行参数对得上：-XX:AOTMode=on 时缓存用不上会直接报错。
     */
    @Test
    void javaUsesTheAotCachesFromTheImage() {
        DockerLanguageDefinition java = DockerJavaCodeSandbox.definition();
        List<String> compile = new ArrayList<>(Arrays.asList(java.getCompileCommand()));
        compile.add(1, "-J-XX:AOTMode=on");
        List<String> run = new ArrayList<>(Arrays.asList(java.getRunCommand(Collections.emptyList())));
        run.add(1, "-XX:AOTMode=on");
        DockerLanguageDefinition strict = new DockerLanguageDefinition(QuestionSubmitLanguageEnum.JAVA,
                java.getImage(), java.getSourceFileName(), compile.toArray(new String[0]),
                run.toArray(new String[0]), null);
        String code = "import com.google.gson.Gson;\n"
                + "public class Main { public static void main(String[] args) { "
                + "System.out.print(new Gson().toJson(new int[]{1, 2})); } }";

        SandboxExecutionResult result = executionEngine.execute(ExecuteCodeRequest.builder()
                .code(code)
                .language("java")
                .cases(Collections.singletonList(inputCase("")))
                .build(), strict);

        assertEquals(SandboxFailureType.NONE, result.getFailureType(), result.getDiagnostic());
        assertEquals(Collections.singletonList("[1,2]"), result.getOutputList());
    }

    /**
     * 验证 Python 用的是镜像里预先编译好的标准库 .pyc。
     */
    @Test
    void pythonLoadsThePrecompiledStandardLibrary() {
        String code = "import json, os\nprint(os.path.exists(json.__cached__), end='')";

        ExecuteCodeResponse response = execute("python", code, Collections.singletonList(inputCase("")));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus());
        assertEquals(Collections.singletonList("True"), response.getOutputList());
    }

    /**
     * 验证直接 include nlohmann/json 的 C++ 代码单独编译：两份同时提交时，编译的时间段不重叠。
     */
    @Test
    void compilesHeavyCppCodeAlone() throws Exception {
        // 编译命令只是睡一会儿，把开始、结束时间写进诊断（带上源文件名，诊断清理时才会保留这一行）
        DockerLanguageDefinition definition = new DockerLanguageDefinition(
                QuestionSubmitLanguageEnum.CPLUSPLUS,
                DockerPythonCodeSandbox.IMAGE,
                "main.cpp",
                new String[]{"python", "-c", "import sys, time; start = time.time(); time.sleep(1.5); "
                        + "sys.stderr.write('main.cpp: %.3f %.3f' % (start, time.time())); sys.exit(1)"},
                new String[]{"./main"},
                null
        );
        ExecuteCodeRequest request = ExecuteCodeRequest.builder()
                .code("#include <nlohmann/json.hpp>\nint main() {}")
                .language("cpp")
                .cases(Collections.singletonList(inputCase("")))
                .build();
        ExecutorService executor = Executors.newFixedThreadPool(2);
        try {
            CountDownLatch ready = new CountDownLatch(2);
            List<Future<SandboxExecutionResult>> futures = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                futures.add(executor.submit(() -> {
                    ready.countDown();
                    ready.await();
                    return executionEngine.execute(request, definition);
                }));
            }
            double[][] spans = new double[2][];
            for (int i = 0; i < 2; i++) {
                SandboxExecutionResult result = futures.get(i).get();
                assertEquals(SandboxFailureType.COMPILE_ERROR, result.getFailureType(), result.getDiagnostic());
                String line = result.getDiagnostic().substring(result.getDiagnostic().indexOf("main.cpp: ") + 10).trim();
                String[] parts = line.split("\\s+");
                spans[i] = new double[]{Double.parseDouble(parts[0]), Double.parseDouble(parts[1])};
            }
            assertTrue(spans[0][1] <= spans[1][0] || spans[1][1] <= spans[0][0],
                    "compilations overlapped: " + Arrays.deepToString(spans));
        } finally {
            executor.shutdownNow();
        }
    }

    /**
     * 验证启动时的清理只删带本服务标签的容器。
     */
    @Test
    void removesLeftoverContainersByLabel() {
        DockerClient dockerClient = DockerClientBuilder.getInstance().build();
        String leftover = null;
        String unrelated = null;
        try {
            leftover = dockerClient.createContainerCmd(DockerPythonCodeSandbox.IMAGE)
                    .withLabels(Collections.singletonMap("oj-code-sandbox", "true"))
                    .withEntrypoint("/bin/sleep").withCmd("60").exec().getId();
            unrelated = dockerClient.createContainerCmd(DockerPythonCodeSandbox.IMAGE)
                    .withEntrypoint("/bin/sleep").withCmd("60").exec().getId();

            assertTrue(executionEngine.removeLeftoverContainers() >= 1);

            String leftoverId = leftover;
            assertThrows(NotFoundException.class,
                    () -> dockerClient.inspectContainerCmd(leftoverId).exec());
            assertNotNull(dockerClient.inspectContainerCmd(unrelated).exec());
        } finally {
            for (String id : new String[]{leftover, unrelated}) {
                if (id != null) {
                    try {
                        dockerClient.removeContainerCmd(id).withForce(true).exec();
                    } catch (Exception ignored) {
                        // 已经删掉了
                    }
                }
            }
            try {
                dockerClient.close();
            } catch (Exception ignored) {
                // 测试结束，关不掉也没关系
            }
        }
    }

    /**
     * 验证五种语言的语法或编译错误均返回源码定位。
     *
     * @param language       请求语言
     * @param code           包含编译错误的源代码
     * @param sourceFileName 预期出现的源文件名
     */
    @ParameterizedTest(name = "{0} reports compile diagnostics")
    @MethodSource("compileErrorPrograms")
    void reportsCompileErrorsForEveryLanguage(String language, String code, String sourceFileName) {
        ExecuteCodeResponse response = execute(language, code, Collections.singletonList(executeCase()));

        assertEquals(ExecuteStatusEnum.COMPILE_ERROR.getValue(), response.getStatus());
        assertTrue(response.getOutputList().isEmpty());
        assertTrue(response.getJudgeInfo().getMessage().startsWith("Compile Error"));
        assertTrue(response.getJudgeInfo().getMessage().contains(sourceFileName));
    }

    /**
     * 验证五种语言的非零退出均返回运行错误诊断。
     *
     * @param language 请求语言
     * @param code     运行时失败的源代码
     */
    @ParameterizedTest(name = "{0} reports runtime diagnostics")
    @MethodSource("runtimeErrorPrograms")
    void reportsRuntimeErrorsForEveryLanguage(String language, String code) {
        ExecuteCodeResponse response = execute(language, code, Collections.singletonList(executeCase()));

        assertEquals(ExecuteStatusEnum.RUNTIME_ERROR.getValue(), response.getStatus());
        assertTrue(response.getJudgeInfo().getMessage().startsWith("Runtime Error"));
        assertTrue(response.getJudgeInfo().getMessage().length() > "Runtime Error".length());
    }

    /**
     * 验证死循环在请求的 CPU 时间上限处被掐断，结果第一行是超时。
     */
    @Test
    void stopsBusyProgramAtCpuTimeLimit() {
        long started = System.currentTimeMillis();
        ExecuteCodeResponse response = execute("javascript", "while (true) {}",
                Collections.singletonList(inputCase("")), 1000L);

        assertEquals(ExecuteStatusEnum.RUNTIME_ERROR.getValue(), response.getStatus());
        assertTrue(response.getJudgeInfo().getMessage().startsWith("Time Limit Exceeded\nCPU time exceeded 1000 ms"),
                response.getJudgeInfo().getMessage());
        assertTrue(response.getJudgeInfo().getTime() >= 1_000L);
        assertTrue(response.getJudgeInfo().getTime() < 2_000L, "time " + response.getJudgeInfo().getTime());
        assertTrue(System.currentTimeMillis() - started < 15_000L);
    }

    /**
     * 验证只睡眠、不占 CPU 的程序按墙钟上限被掐断。
     */
    @Test
    void stopsSleepingProgramAtWallTimeLimit() {
        long started = System.currentTimeMillis();
        ExecuteCodeResponse response = execute("python", "import time\ntime.sleep(30)",
                Collections.singletonList(inputCase("")), 1000L);

        assertEquals(ExecuteStatusEnum.RUNTIME_ERROR.getValue(), response.getStatus());
        assertTrue(response.getJudgeInfo().getMessage().startsWith("Time Limit Exceeded\nWall time exceeded 3000 ms"),
                response.getJudgeInfo().getMessage());
        assertTrue(response.getJudgeInfo().getTime() < 1_000L);
        assertTrue(System.currentTimeMillis() - started < 15_000L);
    }

    /**
     * 验证运行失败后不会为未执行用例补充输出占位值。
     */
    @Test
    void stopsAfterRuntimeFailureWithoutPaddingOutputs() {
        String code = "import sys\n"
                + "value = int(sys.argv[1])\n"
                + "if value == 2:\n"
                + "    raise RuntimeError('stop')\n"
                + "sys.stdout.write(str(value))";

        ExecuteCodeResponse response = execute("python", code, Arrays.asList(
                executeCase("1"),
                executeCase("2"),
                executeCase("3")
        ));

        assertEquals(ExecuteStatusEnum.RUNTIME_ERROR.getValue(), response.getStatus());
        assertEquals(2, response.getOutputList().size());
        assertEquals("1", response.getOutputList().get(0));
    }

    /**
     * 验证用例结束后后台子进程和临时文件不会影响下一个用例。
     */
    @Test
    void isolatesProcessesAndTemporaryFilesBetweenInputs() {
        String code = "import os, subprocess, sys, time\n"
                + "if sys.argv[1] == 'first':\n"
                + "    subprocess.Popen(['sh', '-c', 'sleep 1; touch /tmp/leaked'], "
                + "stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL, start_new_session=True)\n"
                + "    open('/tmp/marker', 'w').close()\n"
                + "    try:\n"
                + "        open('/app/work-marker', 'w').close()\n"
                + "    except OSError:\n"
                + "        pass\n"
                + "    print('first', end='')\n"
                + "else:\n"
                + "    time.sleep(1.5)\n"
                + "    print(os.path.exists('/tmp/marker') or os.path.exists('/tmp/leaked') "
                + "or os.path.exists('/app/work-marker'), end='')";

        ExecuteCodeResponse response = execute("python", code, Arrays.asList(
                executeCase("first"),
                executeCase("second")
        ));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus());
        assertEquals(Arrays.asList("first", "False"), response.getOutputList());
    }

    /**
     * 验证时间是 CPU 时间（毫秒）、内存是常驻内存峰值（KB）：睡眠不计时，写过的内存计入。
     */
    @Test
    void reportsCpuTimeInMillisecondsAndPeakMemoryInKilobytes() {
        String code = "import time\n"
                + "data = b'x' * (int(input()) * 1024 * 1024)\n"
                + "time.sleep(1)\n"
                + "end = time.process_time() + 0.3\n"
                + "while time.process_time() < end:\n"
                + "    pass\n"
                + "print(len(data), end='')";

        ExecuteCodeResponse response = execute("python", code,
                Collections.singletonList(inputCase("64\n")));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus());
        assertEquals(Collections.singletonList("67108864"), response.getOutputList());
        assertTrue(response.getJudgeInfo().getMemory() >= 64L * 1024L, "memory " + response.getJudgeInfo().getMemory());
        assertTrue(response.getJudgeInfo().getMemory() < 160L * 1024L, "memory " + response.getJudgeInfo().getMemory());
        assertTrue(response.getJudgeInfo().getTime() >= 250L, "time " + response.getJudgeInfo().getTime());
        assertTrue(response.getJudgeInfo().getTime() < 1_000L, "time " + response.getJudgeInfo().getTime());
    }

    /**
     * 验证运行容器的内存上限按请求的 memoryLimit 设：同一个程序给 64MB 判内存超限、给 256MB 正常；不传时是 256MB。
     */
    @Test
    void enforcesTheRequestedMemoryLimit() {
        String code = "data = b'x' * (int(input()) * 1024 * 1024)\n"
                + "print(len(data), end='')";

        ExecuteCodeResponse tight = execute("python", code, Collections.singletonList(inputCase("100\n")),
                null, 64L * 1024L);
        assertEquals(ExecuteStatusEnum.RUNTIME_ERROR.getValue(), tight.getStatus());
        assertTrue(tight.getJudgeInfo().getMessage()
                        .startsWith("Memory Limit Exceeded\nKilled after using up the 64 MB memory limit"),
                tight.getJudgeInfo().getMessage());

        ExecuteCodeResponse enough = execute("python", code, Collections.singletonList(inputCase("100\n")),
                null, 256L * 1024L);
        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), enough.getStatus(), enough.getJudgeInfo().getMessage());
        assertEquals(Collections.singletonList("104857600"), enough.getOutputList());

        ExecuteCodeResponse byDefault = execute("python", code, Collections.singletonList(inputCase("300\n")));
        assertEquals(ExecuteStatusEnum.RUNTIME_ERROR.getValue(), byDefault.getStatus());
        assertTrue(byDefault.getJudgeInfo().getMessage()
                        .startsWith("Memory Limit Exceeded\nKilled after using up the 256 MB memory limit"),
                byDefault.getJudgeInfo().getMessage());
    }

    /**
     * 验证两个吃满内存的程序同时跑时都只判内存超限，沙箱照常接着判别的提交。跑几轮：判错（比如 runner 自己被杀）往往是偶发的。
     */
    @Test
    void memoryHungryProgramsRunningTogetherOnlyFailThemselves() throws Exception {
        String hog = "chunks = []\n"
                + "while True:\n"
                + "    chunks.append(b'x' * (16 * 1024 * 1024))";
        ExecutorService pool = Executors.newFixedThreadPool(2);
        try {
            for (int round = 0; round < 3; round++) {
                List<Future<ExecuteCodeResponse>> runs = new ArrayList<>();
                for (int i = 0; i < 2; i++) {
                    runs.add(pool.submit(() -> execute("python", hog, Collections.singletonList(inputCase("")))));
                }
                for (Future<ExecuteCodeResponse> run : runs) {
                    ExecuteCodeResponse response = run.get(120, TimeUnit.SECONDS);
                    String message = "round " + round + ": " + response.getJudgeInfo().getMessage();
                    assertEquals(ExecuteStatusEnum.RUNTIME_ERROR.getValue(), response.getStatus(), message);
                    assertTrue(response.getJudgeInfo().getMessage().startsWith("Memory Limit Exceeded"), message);
                }
            }
        } finally {
            pool.shutdownNow();
        }

        ExecuteCodeResponse next = execute("python", "print('ok', end='')", Collections.singletonList(inputCase("")));
        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), next.getStatus());
        assertEquals(Collections.singletonList("ok"), next.getOutputList());
    }

    /**
     * 验证 Java 程序按容器内存的 60% 用堆：256MB 的容器里放得下 80MB 的数组（默认的四分之一只有 64MB 堆）。
     */
    @Test
    void javaUsesMostOfTheContainerForItsHeap() {
        String code = "public class Main { public static void main(String[] args) { "
                + "long[] data = new long[10 * 1024 * 1024]; "
                + "for (int i = 0; i < data.length; i += 512) { data[i] = i; } "
                + "System.out.print(data.length); } }";

        ExecuteCodeResponse response = execute("java", code, Collections.singletonList(inputCase("")),
                null, 256L * 1024L);

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus(), response.getJudgeInfo().getMessage());
        assertEquals(Collections.singletonList("10485760"), response.getOutputList());
    }

    /**
     * 验证编译阶段的高内存占用不会进入运行阶段峰值。
     */
    @Test
    void excludesCompilationMemoryFromRunPeak() {
        DockerLanguageDefinition definition = new DockerLanguageDefinition(
                QuestionSubmitLanguageEnum.PYTHON,
                DockerPythonCodeSandbox.IMAGE,
                "main.py",
                new String[]{"python", "-c",
                        "import time; data = bytearray(96 * 1024 * 1024); time.sleep(0.2)"},
                new String[]{"python", "main.py"},
                null
        );
        ExecuteCodeRequest request = ExecuteCodeRequest.builder()
                .code("print('ok', end='')")
                .language("python")
                .cases(Collections.singletonList(executeCase()))
                .build();

        SandboxExecutionResult result = executionEngine.execute(request, definition);

        assertEquals(SandboxFailureType.NONE, result.getFailureType());
        assertEquals(Collections.singletonList("ok"), result.getOutputList());
        assertTrue(result.getMaxMemoryKb() > 0L);
        assertTrue(result.getMaxMemoryKb() < 80L * 1024L);
    }

    /**
     * 验证 Docker 镜像不存在时返回沙箱系统错误。
     */
    @Test
    void reportsMissingImageAsSystemError() {
        DockerLanguageDefinition definition = new DockerLanguageDefinition(
                QuestionSubmitLanguageEnum.JAVA,
                "oj-code-sandbox/missing-image:integration-test",
                "Main.java",
                new String[]{"javac", "Main.java"},
                new String[]{"java", "Main"},
                null
        );
        ExecuteCodeRequest request = ExecuteCodeRequest.builder()
                .code("public class Main {}")
                .language("java")
                .cases(Collections.emptyList())
                .build();

        SandboxExecutionResult result = executionEngine.execute(request, definition);

        assertEquals(SandboxFailureType.SYSTEM_ERROR, result.getFailureType());
        assertTrue(result.getDiagnostic().contains("Required Docker image is unavailable"));
    }

    /**
     * 验证编译命令超过阶段上限时返回编译超时。
     */
    @Test
    void terminatesTimedOutCompilation() {
        DockerLanguageDefinition definition = new DockerLanguageDefinition(
                QuestionSubmitLanguageEnum.PYTHON,
                DockerPythonCodeSandbox.IMAGE,
                "main.py",
                new String[]{"sh", "-c", "sleep 31"},
                new String[]{"python", "main.py"},
                null
        );
        ExecuteCodeRequest request = ExecuteCodeRequest.builder()
                .code("print('ok')")
                .language("python")
                .cases(Collections.singletonList(executeCase()))
                .build();

        SandboxExecutionResult result = executionEngine.execute(request, definition);

        assertEquals(SandboxFailureType.COMPILE_ERROR, result.getFailureType());
        assertTrue(result.getDiagnostic().contains("Compilation timed out"));
    }

    /**
     * 验证程序输出超过一 MiB 时终止执行并返回输出上限错误。
     */
    @Test
    void enforcesOutputLimit() {
        String code = "import sys\nsys.stdout.write('x' * (1024 * 1024 + 1024))";

        ExecuteCodeResponse response = execute("python", code, Collections.singletonList(executeCase()));

        assertEquals(ExecuteStatusEnum.RUNTIME_ERROR.getValue(), response.getStatus());
        assertTrue(response.getJudgeInfo().getMessage().startsWith("Output Limit Exceeded"));
    }

    /**
     * 验证执行容器不能访问外部网络。
     */
    @Test
    void blocksExternalNetworkAccess() {
        String code = "import socket\nsocket.create_connection(('1.1.1.1', 53), timeout=1)";

        ExecuteCodeResponse response = execute("python", code, Collections.singletonList(executeCase()));

        assertEquals(ExecuteStatusEnum.RUNTIME_ERROR.getValue(), response.getStatus());
        assertTrue(response.getJudgeInfo().getMessage().startsWith("Runtime Error"));
    }

    /**
     * 验证容器根文件系统保持只读。
     */
    @Test
    void keepsContainerRootFilesystemReadOnly() {
        String code = "with open('/sandbox-write-test', 'w') as file:\n    file.write('blocked')";

        ExecuteCodeResponse response = execute("python", code, Collections.singletonList(executeCase()));

        assertEquals(ExecuteStatusEnum.RUNTIME_ERROR.getValue(), response.getStatus());
        assertTrue(response.getJudgeInfo().getMessage().startsWith("Runtime Error"));
    }

    /**
     * 验证结构化参数在空格、空串、JSON 文本和 shell 元字符处保持边界。
     */
    @Test
    void preservesStructuredArgumentBoundariesWithoutShellInterpretation() {
        String code = "import json, sys\n"
                + "sys.stdout.write(json.dumps(sys.argv[1:], separators=(',', ':')))";

        ExecuteCodeResponse response = execute("python", code, Arrays.asList(
                executeCase("hello world", ""),
                executeCase("[1,2,3]", "4"),
                executeCase("[[1,2],[3,4]]"),
                executeCase("& calc", "$(command)")
        ));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus());
        assertEquals(Arrays.asList(
                "[\"hello world\",\"\"]",
                "[\"[1,2,3]\",\"4\"]",
                "[\"[[1,2],[3,4]]\"]",
                "[\"& calc\",\"$(command)\"]"
        ), response.getOutputList());
    }

    /**
     * 验证标准输出的空格和换行不会被沙箱规范化。
     */
    @Test
    void returnsRawStandardOutput() {
        String code = "import sys\nsys.stdout.write('  leading\\ntrailing  \\n')";

        ExecuteCodeResponse response = execute("python", code, Collections.singletonList(executeCase()));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus());
        assertEquals(Collections.singletonList("  leading\ntrailing  \n"), response.getOutputList());
    }

    /**
     * 验证标准输入原样交给程序：空格、换行、引号、shell 元字符和中文都不变，空输入就是 EOF。
     */
    @Test
    void passesStandardInputThroughUnchanged() {
        String input = "  hello world\n\"$(command)\" & calc\n中文 ✓\n\n";
        ExecuteCodeResponse response = execute("python", "import sys\nsys.stdout.write(sys.stdin.read())",
                Arrays.asList(inputCase(input), inputCase("")));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus());
        assertEquals(Arrays.asList(input, ""), response.getOutputList());
    }

    /**
     * 验证几 MB 的一行输入能完整读到（命令行参数单个最多 128KB，这正是改用标准输入的原因）。
     */
    @Test
    void readsMegabytesOfInput() {
        StringBuilder input = new StringBuilder("[");
        long expected = 0L;
        for (int i = 0; i < 600_000; i++) {
            if (i > 0) {
                input.append(',');
            }
            input.append(i);
            expected += i;
        }
        input.append("]\n");
        String code = "import json\nprint(sum(json.loads(input())), end='')";

        ExecuteCodeResponse response = execute("python", code, Collections.singletonList(inputCase(input.toString())));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus(), response.getJudgeInfo().getMessage());
        assertEquals(Collections.singletonList(String.valueOf(expected)), response.getOutputList());
    }

    /**
     * 验证用光容器内存被 OOM 杀掉时判内存超限，而不是运行错误。
     */
    @Test
    void reportsMemoryLimitWhenKilledForMemory() {
        ExecuteCodeResponse response = execute("python", "data = b'x' * (700 * 1024 * 1024)\nprint(len(data))",
                Collections.singletonList(inputCase("")));

        assertEquals(ExecuteStatusEnum.RUNTIME_ERROR.getValue(), response.getStatus(), response.getJudgeInfo().getMessage());
        assertTrue(response.getJudgeInfo().getMessage().startsWith("Memory Limit Exceeded"),
                response.getJudgeInfo().getMessage());
    }

    /**
     * 验证 fork 炸弹被进程数上限挡住，留下的进程在下一个用例前被清掉。
     */
    @Test
    void containsForkBombsAndCleansUpBeforeTheNextCase() {
        String code = "import os, time\n"
                + "if input() == 'bomb':\n"
                + "    count = 0\n"
                + "    try:\n"
                + "        for _ in range(1000):\n"
                + "            if os.fork() == 0:\n"
                + "                time.sleep(30)\n"
                + "                os._exit(0)\n"
                + "            count += 1\n"
                + "    except OSError:\n"
                + "        pass\n"
                + "    print('limited' if count < 64 else count, end='')\n"
                + "else:\n"
                + "    pid = os.fork()\n"
                + "    if pid == 0:\n"
                + "        os._exit(0)\n"
                + "    os.waitpid(pid, 0)\n"
                + "    print('ok', end='')";
        long started = System.currentTimeMillis();

        ExecuteCodeResponse response = execute("python", code, Arrays.asList(inputCase("bomb\n"), inputCase("check\n")));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus(), response.getJudgeInfo().getMessage());
        assertEquals(Arrays.asList("limited", "ok"), response.getOutputList());
        assertTrue(System.currentTimeMillis() - started < 20_000L);
    }

    /**
     * 验证用户程序以 nobody 身份运行，杀不掉 runner。
     */
    @Test
    void runsUserCodeAsNobodyThatCannotKillTheRunner() {
        String code = "import os, signal\n"
                + "try:\n"
                + "    os.kill(os.getppid(), signal.SIGKILL)\n"
                + "    result = 'killed'\n"
                + "except PermissionError:\n"
                + "    result = 'blocked'\n"
                + "print(os.getuid(), result, end='')";

        ExecuteCodeResponse response = execute("python", code, Arrays.asList(inputCase(""), inputCase("")));

        assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus(), response.getJudgeInfo().getMessage());
        assertEquals(Arrays.asList("65534 blocked", "65534 blocked"), response.getOutputList());
    }

    /**
     * 验证同一段计算多次提交时 CPU 时间稳定（不受 docker exec 等调度开销影响）。
     */
    @Test
    void measuresTheSameWorkConsistently() {
        String code = "#include <iostream>\n"
                + "int main() { volatile unsigned long long x = 0; "
                + "for (unsigned long long i = 0; i < 300000000ULL; i++) x += i; std::cout << \"done\"; }";
        long[] times = new long[3];
        for (int i = 0; i < times.length; i++) {
            ExecuteCodeResponse response = execute("cpp", code, Collections.singletonList(inputCase("")), 5000L);
            assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus(), response.getJudgeInfo().getMessage());
            times[i] = response.getJudgeInfo().getTime();
        }
        long min = Arrays.stream(times).min().getAsLong();
        long max = Arrays.stream(times).max().getAsLong();
        System.out.println("[timing] same C++ loop, CPU ms: " + Arrays.toString(times));
        assertTrue(min >= 50L, Arrays.toString(times));
        assertTrue(max - min <= Math.max(100L, min * 3L / 10L), Arrays.toString(times));
    }

    /**
     * 打印各语言空程序的 CPU 时间和内存，作为后端语言补偿的参考（只检查跑得通）。
     */
    @Test
    void printsLanguageBaselines() {
        String[][] programs = {
                {"java", "public class Main { public static void main(String[] args) { System.out.print(1); } }"},
                {"cpp", "#include <iostream>\nint main() { std::cout << 1; }"},
                {"go", "package main\nimport \"fmt\"\nfunc main() { fmt.Print(1) }"},
                {"python", "print(1, end='')"},
                {"javascript", "process.stdout.write('1');"},
        };
        for (String[] program : programs) {
            ExecuteCodeResponse response = execute(program[0], program[1],
                    Arrays.asList(inputCase(""), inputCase(""), inputCase("")));
            assertEquals(ExecuteStatusEnum.ACCEPTED.getValue(), response.getStatus(), response.getJudgeInfo().getMessage());
            System.out.println("[baseline] " + program[0] + " cpu=" + response.getJudgeInfo().getTime()
                    + "ms memory=" + response.getJudgeInfo().getMemory() + "KB");
        }
    }

    private ExecuteCodeResponse execute(String language, String code, java.util.List<ExecuteCaseRequest> cases,
                                        Long timeLimit) {
        return execute(language, code, cases, timeLimit, null);
    }

    private ExecuteCodeResponse execute(String language, String code, java.util.List<ExecuteCaseRequest> cases,
                                        Long timeLimit, Long memoryLimit) {
        ExecuteCodeRequest request = ExecuteCodeRequest.builder()
                .language(language)
                .code(code)
                .cases(cases)
                .timeLimit(timeLimit)
                .memoryLimit(memoryLimit)
                .build();
        return post(request);
    }

    /**
     * 通过真实 HTTP 接口执行代码并返回响应体。
     *
     * @param language 请求语言
     * @param code     用户源代码
     * @param cases    结构化执行用例
     * @return 代码执行响应
     */
    private ExecuteCodeResponse execute(String language, String code, java.util.List<ExecuteCaseRequest> cases) {
        return execute(language, code, cases, null);
    }

    private ExecuteCodeResponse post(ExecuteCodeRequest request) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);

        ResponseEntity<String> response = restTemplate.postForEntity(
                "/executeCode",
                new HttpEntity<>(request, headers),
                String.class
        );

        assertEquals(HttpStatus.OK, response.getStatusCode(), "Response body: " + response.getBody());
        assertNotNull(response.getBody());
        try {
            return objectMapper.readValue(response.getBody(), ExecuteCodeResponse.class);
        } catch (JsonProcessingException e) {
            throw new AssertionError("Invalid executeCode response: " + response.getBody(), e);
        }
    }
}
