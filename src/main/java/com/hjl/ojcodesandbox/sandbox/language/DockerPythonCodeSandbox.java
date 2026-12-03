package com.hjl.ojcodesandbox.sandbox.language;

import com.hjl.ojcodesandbox.model.QuestionSubmitLanguageEnum;
import com.hjl.ojcodesandbox.sandbox.docker.DockerExecutionEngine;
import org.springframework.stereotype.Component;

/**
 * 使用 Python 3.14 检查并执行 Python 代码。
 *
 * <p>镜像（deploy/docker/python）里有判题读写库（from oj import ListNode, TreeNode），标准库和它都已经编译成 .pyc，运行时直接用。容器环境里不能设置 PYTHONPYCACHEPREFIX：
 * 设了以后 Python 只去那个目录找 .pyc，镜像里的就用不上了。
 *
 * <p>只有检查语法那一步设它：py_compile 默认把 main.py 的 .pyc 写进工作目录的 __pycache__，编译容器里是 root 写的，
 * 沙箱服务的账号删不掉这个目录，每次请求都会留下一个工作目录。
 */
@Component
public class DockerPythonCodeSandbox extends AbstractDockerCodeSandbox {

    public static final String IMAGE = "oj-code-sandbox/python:3.14-r2";

    /**
     * 检查语法：.pyc 写到容器的 /tmp（用完就扔），不写进工作目录
     */
    static final String[] COMPILE_COMMAND = {
            "env", "PYTHONPYCACHEPREFIX=/tmp/python-cache", "python", "-m", "py_compile", "main.py"
    };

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
                COMPILE_COMMAND,
                new String[]{"python", "main.py"},
                null
        );
    }
}
