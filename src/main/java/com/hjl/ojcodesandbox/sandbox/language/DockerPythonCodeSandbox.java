package com.hjl.ojcodesandbox.sandbox.language;

import com.hjl.ojcodesandbox.model.QuestionSubmitLanguageEnum;
import com.hjl.ojcodesandbox.sandbox.docker.DockerExecutionEngine;
import org.springframework.stereotype.Component;

/**
 * 使用 Python 3.14 检查并执行 Python 代码。
 *
 * <p>镜像（deploy/docker/python）里标准库已经编译成 .pyc，运行时直接用。不要设置 PYTHONPYCACHEPREFIX：
 * 设了以后 Python 只去那个目录找 .pyc，镜像里的就用不上了。
 */
@Component
public class DockerPythonCodeSandbox extends AbstractDockerCodeSandbox {

    public static final String IMAGE = "oj-code-sandbox/python:3.14-r1";

    /**
     * 创建 Python Docker 沙箱。
     *
     * @param executionEngine Docker 执行引擎
     */
    public DockerPythonCodeSandbox(DockerExecutionEngine executionEngine) {
        super(executionEngine, definition());
    }

    /**
     * Python 的镜像和检查、运行命令
     */
    public static DockerLanguageDefinition definition() {
        return new DockerLanguageDefinition(
                QuestionSubmitLanguageEnum.PYTHON,
                IMAGE,
                "main.py",
                new String[]{"python", "-m", "py_compile", "main.py"},
                new String[]{"python", "main.py"},
                null
        );
    }
}
