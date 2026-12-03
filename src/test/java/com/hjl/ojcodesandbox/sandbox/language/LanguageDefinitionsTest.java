package com.hjl.ojcodesandbox.sandbox.language;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Paths;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * 语言定义和镜像构建之间要对得上的地方：对不上时不会报错，只会悄悄变慢，所以在这里检查。
 */
class LanguageDefinitionsTest {

    private static String read(String path) throws IOException {
        return new String(Files.readAllBytes(Paths.get(path)), StandardCharsets.UTF_8);
    }

    @Test
    void cppCompilesWithTheFlagsThePrecompiledHeaderWasBuiltWith() throws IOException {
        Matcher flags = Pattern.compile("ARG CXXFLAGS=\"([^\"]+)\"").matcher(read("deploy/docker/cpp/Dockerfile"));
        assertTrue(flags.find());
        List<String> command = Arrays.asList(DockerCppCodeSandbox.definition().getCompileCommand());
        for (String flag : flags.group(1).split(" ")) {
            assertTrue(command.contains(flag), flag);
        }

        int include = command.indexOf("-include");
        assertEquals("bits/stdc++.h", command.get(include + 1));
        assertTrue(command.indexOf("-I/opt/oj/pch") < include);
        assertTrue(command.indexOf("-loj") > command.indexOf("main.cpp"));
    }

    @Test
    void javaRunsWithTheClasspathAndGcTheAotCacheWasBuiltWith() throws IOException {
        String dockerfile = read("deploy/docker/java/Dockerfile");
        assertTrue(dockerfile.contains("-cp " + DockerJavaCodeSandbox.AOT_CLASSPATH + " "));
        assertTrue(dockerfile.contains("-XX:AOTCacheOutput=/opt/oj/app.aot -XX:+UseSerialGC"));

        List<String> run = Arrays.asList(DockerJavaCodeSandbox.definition().getRunCommand(Collections.emptyList()));
        assertTrue(run.contains("-XX:AOTCache=/opt/oj/app.aot"));
        assertTrue(run.contains("-XX:+UseSerialGC"));
        assertEquals(DockerJavaCodeSandbox.AOT_CLASSPATH + ":/app", run.get(run.indexOf("-cp") + 1));

        List<String> compile = Arrays.asList(DockerJavaCodeSandbox.definition().getCompileCommand());
        assertTrue(compile.contains("-J-XX:AOTCache=/opt/oj/javac.aot"));
        assertTrue(compile.contains("-J-XX:+UseSerialGC"));
    }

    @Test
    void pythonRunsWithThePrecompiledLibraryAndCompilesOutsideTheWorkingDirectory() {
        // 运行时不能改 .pyc 的位置，否则用不上镜像里预编译的标准库
        for (String variable : DockerPythonCodeSandbox.definition().getEnvironment()) {
            assertFalse(variable.startsWith("PYTHONPYCACHEPREFIX="), variable);
        }
        // 检查语法时 .pyc 写到 /tmp：写进工作目录的 __pycache__ 归 root，沙箱服务删不掉
        List<String> compile = Arrays.asList(DockerPythonCodeSandbox.definition().getCompileCommand());
        assertTrue(compile.contains("PYTHONPYCACHEPREFIX=/tmp/python-cache"));
    }

    @Test
    void imagesMatchTheDeploymentScripts() throws IOException {
        String prepare = read("deploy/prepare-sandbox-images.sh");
        String install = read("deploy/install-oj-sandbox.sh");
        for (String image : new String[]{DockerCppCodeSandbox.IMAGE, DockerJavaCodeSandbox.IMAGE,
                DockerPythonCodeSandbox.IMAGE, DockerGoCodeSandbox.IMAGE, DockerJavaScriptCodeSandbox.IMAGE}) {
            assertTrue(prepare.contains("\"" + image + "\""), image);
            assertTrue(install.contains("\"" + image + "\""), image);
        }
        assertTrue(prepare.contains("GO_CACHE_VOLUME=\"" + DockerGoCodeSandbox.definition().getCompileCacheVolumeName()
                + "\""));
    }
}
