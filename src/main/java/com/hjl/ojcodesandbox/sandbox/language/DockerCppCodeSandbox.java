package com.hjl.ojcodesandbox.sandbox.language;

import com.hjl.ojcodesandbox.model.QuestionSubmitLanguageEnum;
import com.hjl.ojcodesandbox.sandbox.docker.DockerExecutionEngine;
import org.springframework.stereotype.Component;

/**
 * 使用 GCC 15 编译并执行 C++17 代码。
 *
 * <p>镜像（deploy/docker/cpp）里有判题读写库：头文件在 /opt/oj/include（oj/io.hpp 等），JSON 的解析和生成
 * 预先编译在 /opt/oj/lib/liboj.a，用户代码不用每次编译 JSON 库；链表 oj/list.hpp、二叉树 oj/tree.hpp；
 * 还有 bits/stdc++.h 的预编译头（/opt/oj/pch）。
 */
@Component
public class DockerCppCodeSandbox extends AbstractDockerCodeSandbox {

    public static final String IMAGE = "oj-code-sandbox/cpp:gcc15-r2";

    /**
     * 编译命令。
     * <ul>
     *     <li>-O2 -std=c++17 要和镜像里生成预编译头时的参数一致（Dockerfile 的 CXXFLAGS），否则预编译头用不上；</li>
     *     <li>--param ggc-*：让 GCC 勤回收内存，编译重的代码（例如直接 include nlohmann/json）时内存峰值低得多；</li>
     *     <li>-include bits/stdc++.h：先带上预编译好的标准库，用户自己怎么写 include 都不用再解析它；</li>
     *     <li>-loj：链接判题读写库，没用到时链接器不会带进来。</li>
     * </ul>
     */
    static final String[] COMPILE_COMMAND = {
            "g++", "main.cpp", "-O2", "-std=c++17", "-pipe",
            "--param", "ggc-min-expand=10", "--param", "ggc-min-heapsize=32768",
            "-I/opt/oj/pch", "-include", "bits/stdc++.h",
            "-I/opt/oj/include", "-o", "main", "-L/opt/oj/lib", "-loj"
    };

    /**
     * 创建 C++ Docker 沙箱。
     *
     * @param executionEngine Docker 执行引擎
     */
    public DockerCppCodeSandbox(DockerExecutionEngine executionEngine) {
        super(executionEngine, definition());
    }

    /**
     * C++ 的镜像和编译运行命令
     */
    public static DockerLanguageDefinition definition() {
        return new DockerLanguageDefinition(
                QuestionSubmitLanguageEnum.CPLUSPLUS,
                IMAGE,
                "main.cpp",
                COMPILE_COMMAND,
                new String[]{"./main"},
                null
        );
    }
}
