package com.hjl.ojcodesandbox.sandbox.language;

import com.hjl.ojcodesandbox.model.QuestionSubmitLanguageEnum;
import com.hjl.ojcodesandbox.sandbox.docker.DockerExecutionEngine;
import org.springframework.stereotype.Component;

/**
 * 使用 Eclipse Temurin JDK 25 执行 Java 代码。
 *
 * <p>镜像（deploy/docker/java）构建时生成了 AOT 缓存：/opt/oj/app.aot 给运行用户程序的 JVM，/opt/oj/javac.aot 给 javac，
 * 启动时不用再加载、链接 JDK 和 Gson 的常用类。缓存对不上（类路径、GC 不一致）时 JVM 不用它，照常运行，只是慢一些。
 */
@Component
public class DockerJavaCodeSandbox extends AbstractDockerCodeSandbox {

    public static final String IMAGE = "oj-code-sandbox/java:temurin25-r2";

    /**
     * 用户代码能用的库：Gson 和判题读写库（链表 oj.io.ListNode、二叉树 oj.io.TreeNode、认得它们的 oj.io.Json.gson()）
     */
    static final String LIBRARY_CLASSPATH = "/opt/libs/gson.jar:/opt/libs/oj-io.jar";

    /**
     * 生成缓存时的类路径；运行时的类路径必须以它开头，用户代码所在的 /app 只能放在后面
     */
    static final String AOT_CLASSPATH = "/opt/libs/gson.jar:/opt/libs/oj-io.jar:/opt/oj/oj-aot.jar";

    /**
     * 编译命令：javac 用缓存，并且只用 C1 编译器（javac 运行时间短，等不到 C2 发挥作用）
     */
    static final String[] COMPILE_COMMAND = {
            "javac", "-J-XX:AOTCache=/opt/oj/javac.aot", "-J-XX:+UseSerialGC", "-J-XX:TieredStopAtLevel=1",
            "-encoding", "UTF-8", "-cp", LIBRARY_CLASSPATH, "Main.java"
    };

    /**
     * 运行命令：用缓存；GC 和生成缓存时一致；JVM 自己的日志只写标准错误，不会混进程序的输出。
     * 运行用户程序时保留 C2，算得多的题只用 C1 会慢好几倍。
     * 堆上限按容器内存的 60% 算（默认只给四分之一，256MB 的容器只有 64MB 堆）：JVM 自己还要 40MB 左右，
     * 堆再大的话，堆还没用完容器就被杀掉了，垃圾没来得及回收的程序会被误判内存超限
     */
    static final String[] RUN_COMMAND = {
            "java", "-XX:AOTCache=/opt/oj/app.aot", "-XX:+UseSerialGC", "-XX:MaxRAMPercentage=60",
            "-Xlog:disable", "-Xlog:all=warning:stderr",
            "-cp", AOT_CLASSPATH + ":/app", "Main"
    };

    /**
     * 创建 Java Docker 沙箱。
     *
     * @param executionEngine Docker 执行引擎
     */
    public DockerJavaCodeSandbox(DockerExecutionEngine executionEngine) {
        super(executionEngine, definition());
    }

    /**
     * Java 的镜像和编译运行命令
     */
    public static DockerLanguageDefinition definition() {
        return new DockerLanguageDefinition(
                QuestionSubmitLanguageEnum.JAVA,
                IMAGE,
                "Main.java",
                COMPILE_COMMAND,
                RUN_COMMAND,
                null
        );
    }
}
