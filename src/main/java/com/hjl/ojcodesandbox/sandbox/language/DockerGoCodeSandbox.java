package com.hjl.ojcodesandbox.sandbox.language;

import com.hjl.ojcodesandbox.model.QuestionSubmitLanguageEnum;
import com.hjl.ojcodesandbox.sandbox.docker.DockerExecutionEngine;
import org.springframework.stereotype.Component;

/**
 * 使用 Go 1.25 编译并执行 Go 代码。
 *
 * <p>镜像（deploy/docker/go）里有判题读写库 oj（链表、二叉树），放在 Go 的标准库目录，没有 go.mod 也能 import "oj"。
 * 编译缓存放在 named volume oj-gocache 里，标准库的构建产物跨提交复用；部署时由 prepare-sandbox-images.sh 预热。
 */
@Component
public class DockerGoCodeSandbox extends AbstractDockerCodeSandbox {

    public static final String IMAGE = "oj-code-sandbox/go:1.25-r1";

    /**
     * 编译命令：-s -w 去掉符号表和调试信息，链接快一些；出错时的堆栈仍然带函数名和行号
     */
    static final String[] COMPILE_COMMAND = {"go", "build", "-ldflags=-s -w", "-o", "main", "main.go"};

    /**
     * 创建 Go Docker 沙箱。
     *
     * @param executionEngine Docker 执行引擎
     */
    public DockerGoCodeSandbox(DockerExecutionEngine executionEngine) {
        super(executionEngine, definition());
    }

    /**
     * Go 的镜像和编译运行命令
     */
    public static DockerLanguageDefinition definition() {
        return new DockerLanguageDefinition(
                QuestionSubmitLanguageEnum.GOLANG,
                IMAGE,
                "main.go",
                COMPILE_COMMAND,
                new String[]{"./main"},
                "oj-gocache:/tmp/go-build",
                "GOCACHE=/tmp/go-build",
                "HOME=/tmp"
        );
    }
}
