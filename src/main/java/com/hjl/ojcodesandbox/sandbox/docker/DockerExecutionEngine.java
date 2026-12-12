package com.hjl.ojcodesandbox.sandbox.docker;

import cn.hutool.core.io.FileUtil;
import cn.hutool.core.util.StrUtil;
import com.github.dockerjava.api.DockerClient;
import com.github.dockerjava.api.command.CreateContainerResponse;
import com.github.dockerjava.api.command.ExecCreateCmd;
import com.github.dockerjava.api.command.ExecCreateCmdResponse;
import com.github.dockerjava.api.command.InspectExecResponse;
import com.github.dockerjava.api.exception.NotFoundException;
import com.github.dockerjava.api.model.AccessMode;
import com.github.dockerjava.api.model.Bind;
import com.github.dockerjava.api.model.Capability;
import com.github.dockerjava.api.model.Container;
import com.github.dockerjava.api.model.HostConfig;
import com.github.dockerjava.api.model.Volume;
import com.github.dockerjava.core.DockerClientBuilder;
import com.github.dockerjava.core.command.ExecStartResultCallback;
import com.hjl.ojcodesandbox.model.ExecuteCaseRequest;
import com.hjl.ojcodesandbox.model.ExecuteCodeRequest;
import com.hjl.ojcodesandbox.sandbox.language.DockerLanguageDefinition;
import com.hjl.ojcodesandbox.sandbox.result.DiagnosticSanitizer;
import com.hjl.ojcodesandbox.sandbox.result.SandboxExecutionResult;
import com.hjl.ojcodesandbox.sandbox.result.SandboxFailureType;
import com.hjl.ojcodesandbox.sandbox.runner.RunnerCaseResult;
import com.hjl.ojcodesandbox.sandbox.runner.RunnerOutputParser;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.system.ApplicationHome;
import org.springframework.stereotype.Component;

import javax.annotation.PostConstruct;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.nio.file.StandardCopyOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;

/**
 * 在受限 Docker 容器中编译代码，再用 oj-runner 在一个运行容器里依次跑完所有用例。
 *
 * <p>每次请求两个容器：编译容器（可写工作目录、2 核）和运行容器（只读工作目录、1 核）。
 * 运行容器只启动一次，由 runner 负责每个用例的输入、计时（CPU 时间）、内存峰值、超限和用例之间的清理，
 * 用户程序以 nobody 身份运行，见 runner/oj-runner.c。
 */
@Slf4j
@Component
public class DockerExecutionEngine {

    private static final String WORK_DIR_NAME = "tmpCode";

    private static final String CONTAINER_WORK_DIR = "/app";

    /**
     * 用例文件目录（相对工作目录）：&lt;i&gt;.in 是标准输入，&lt;i&gt;.args 是以 \0 分隔的追加参数
     */
    private static final String CASE_DIR_NAME = ".cases";

    private static final String CONTAINER_RUNNER_PATH = "/oj-runner";

    /**
     * 编译容器的内存上限：编译器是可信的程序，用量受编译超时约束（直接 include nlohmann/json 的 C++ 代码实测峰值 146MB）
     */
    private static final long COMPILE_MEMORY_LIMIT_BYTES = 512L * 1024L * 1024L;

    /**
     * 运行容器的内存上限（KB）：来自请求的 memoryLimit，不传用默认值，夹在最小值和最大值之间。
     * 沙箱、MySQL 和后端在同一台 1.6GB 内存的机器上，两个运行容器同时吃满也不能把它们挤掉
     */
    public static final long DEFAULT_MEMORY_LIMIT_KB = 256L * 1024L;

    public static final long MIN_MEMORY_LIMIT_KB = 64L * 1024L;

    public static final long MAX_MEMORY_LIMIT_KB = 256L * 1024L;

    /**
     * 编译容器里进程的 oom_score_adj：机器内存不够时内核先杀编译器，保住 MySQL、后端和沙箱自己。
     */
    static final int COMPILE_OOM_SCORE_ADJ = 1000;

    /**
     * 运行容器的 oom_score_adj：Docker 把它用在 1 号进程和 docker exec 起的 runner 上，-1000 是内核不会因为内存不够杀它们。
     * 用户程序由 runner 设成 1000（调高不需要特权），是容器里唯一会被杀的。用户程序被杀以后内存过一会儿才还回来，
     * 这期间 runner 再申请内存会再触发一次 OOM：以前 runner 和 1 号进程是 0，内核会杀掉其中一个，结果就丢了（判成系统错误）
     */
    static final int RUN_OOM_SCORE_ADJ = -1000;

    private static final long CPU_LIMIT = 1_000_000_000L;

    /**
     * 编译容器 CPU 上限（2 核，按当前 2 vCPU 的服务器设定，换机器时按核数调整）。编译是短时高 CPU 需求的任务，
     * 且受 COMPILE_TIMEOUT_MILLIS 保护，多给 CPU 能显著加快 Go 等并行编译；运行容器保持 CPU_LIMIT（1 核）防止恶意代码吃满 CPU。
     */
    private static final long COMPILE_CPU_LIMIT = 2_000_000_000L;

    private static final long PID_LIMIT = 64L;

    /**
     * 编译超时，从拿到编译名额后算起。后端的调用超时要大于「排队等名额的上限 + 编译超时 + 用例数 × (墙钟上限 + 1 秒)」
     */
    private static final long COMPILE_TIMEOUT_MILLIS = 30_000L;

    /**
     * 等编译名额最多等这么久（见 CompileSlots）；等不到按系统错误返回，用户重新提交即可
     */
    static final long COMPILE_QUEUE_TIMEOUT_MILLIS = 30_000L;

    /**
     * 等名额超过这么久记一条日志，用来判断名额够不够
     */
    private static final long COMPILE_QUEUE_LOG_MILLIS = 1_000L;

    /**
     * 本服务创建的容器都打上这个标签，启动时按它清理上次异常退出时没删掉的容器
     */
    static final String CONTAINER_LABEL = "oj-code-sandbox";

    /**
     * 命令的输出流结束后，Docker 记下退出码可能还要一会儿（容器里刚有进程被 OOM 杀掉时更明显），最多等这么久
     */
    private static final long EXIT_CODE_WAIT_MILLIS = 2_000L;

    /**
     * 请求没带时间上限（旧调用方）时每个用例的 CPU 时间上限
     */
    public static final long DEFAULT_TIME_LIMIT_MILLIS = 8_000L;

    /**
     * 请求能设的最大 CPU 时间上限
     */
    public static final long MAX_TIME_LIMIT_MILLIS = 10_000L;

    private static final int OUTPUT_LIMIT_BYTES = 1024 * 1024;

    private static final int TOTAL_OUTPUT_LIMIT_BYTES = 16 * 1024 * 1024;

    private static final int STDERR_LIMIT_BYTES = 64 * 1024;

    /**
     * 用户程序的栈上限：放宽到 256MB，C++ 深递归不会因为默认 8MB 栈而崩（内存总量仍受容器限制）
     */
    private static final long STACK_LIMIT_KB = 256L * 1024L;

    /**
     * 用户程序降到的身份（nobody）
     */
    private static final int SANDBOX_UID = 65534;

    private static final int SANDBOX_GID = 65534;

    /**
     * 宿主机上 oj-runner 的路径（静态编译的单个可执行文件），只读挂进运行容器；留空时自己找，见 resolveRunner
     */
    @Value("${codesandbox.runner-path:}")
    private String runnerPath;

    /**
     * 启动时删掉带本服务标签的容器（生产开启）。同一台机器上只能有一个沙箱实例开着它
     */
    @Value("${codesandbox.remove-leftover-containers:false}")
    private boolean removeLeftoverContainersOnStart;

    private final CompileSlots compileSlots = new CompileSlots();

    /**
     * 为一次请求编译一次代码，再按输入顺序运行全部用例。
     *
     * @param request            代码执行请求
     * @param languageDefinition 语言执行定义
     * @return 不依赖 HTTP 模型的沙箱执行结果
     */
    public SandboxExecutionResult execute(ExecuteCodeRequest request,
                                          DockerLanguageDefinition languageDefinition) {
        File sourceFile = null;
        DockerClient dockerClient = null;
        String compileContainerId = null;
        String runContainerId = null;

        try {
            sourceFile = saveSourceCode(request.getCode(), languageDefinition.getSourceFileName());
            File workingDirectory = sourceFile.getParentFile();
            dockerClient = createDockerClient();
            compileContainerId = createContainer(dockerClient, workingDirectory, languageDefinition,
                    AccessMode.rw, COMPILE_CPU_LIMIT, COMPILE_MEMORY_LIMIT_BYTES, null);
            dockerClient.startContainerCmd(compileContainerId).exec();

            int permits = CompileSlots.permitsFor(languageDefinition.getLanguage(), request.getCode());
            long queuedAt = System.nanoTime();
            if (!compileSlots.acquire(permits, COMPILE_QUEUE_TIMEOUT_MILLIS)) {
                log.warn("No compile slot within {} ms, language={}, permits={}", COMPILE_QUEUE_TIMEOUT_MILLIS,
                        languageDefinition.getLanguage().getValue(), permits);
                return systemFailure(new ArrayList<>(), "Too many compilations in progress, please try again later");
            }
            DockerCommandResult compileResult;
            try {
                long waitedMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - queuedAt);
                if (waitedMillis >= COMPILE_QUEUE_LOG_MILLIS) {
                    log.info("Waited {} ms for a compile slot, language={}, permits={}", waitedMillis,
                            languageDefinition.getLanguage().getValue(), permits);
                }
                compileResult = executeCommand(dockerClient, compileContainerId,
                        languageDefinition.getCompileCommand(), null, COMPILE_TIMEOUT_MILLIS, OUTPUT_LIMIT_BYTES);
                if (compileResult.isTimedOut()) {
                    // 超时的编译进程可能还在跑：删掉容器、内存释放了再让出名额
                    removeContainer(dockerClient, compileContainerId);
                    compileContainerId = null;
                }
            } finally {
                compileSlots.release(permits);
            }
            if (compileResult.isTimedOut()) {
                return compileFailure("Compilation timed out after " + COMPILE_TIMEOUT_MILLIS + " ms",
                        languageDefinition, compileResult.getTimeMillis());
            }
            if (compileResult.getExitCode() == null) {
                return systemFailure(new ArrayList<>(), "Unable to read compiler exit code");
            }
            if (compileResult.getExitCode() != 0L) {
                return compileFailure(compileDiagnostic(compileResult), languageDefinition,
                        compileResult.getTimeMillis());
            }
            removeContainer(dockerClient, compileContainerId);
            compileContainerId = null;

            List<ExecuteCaseRequest> cases = request.getCases() == null
                    ? Collections.emptyList() : request.getCases();
            if (cases.isEmpty()) {
                return SandboxExecutionResult.success(new ArrayList<>(), 0L, 0L);
            }
            Path runner = resolveRunner();
            writeCases(workingDirectory, cases);
            long memoryLimitKb = memoryLimitOf(request);
            runContainerId = createContainer(dockerClient, workingDirectory, languageDefinition,
                    AccessMode.ro, CPU_LIMIT, memoryLimitKb * 1024L, runner);
            dockerClient.startContainerCmd(runContainerId).exec();

            long timeLimit = timeLimitOf(request);
            long wallLimit = wallLimitOf(timeLimit);
            DockerCommandResult runnerResult = executeCommand(dockerClient, runContainerId,
                    runnerCommand(languageDefinition, cases.size(), timeLimit, wallLimit), "0:0",
                    cases.size() * (wallLimit + 1_000L) + 5_000L, runnerOutputLimit(cases.size()));
            return toExecutionResult(runnerResult, cases.size(), timeLimit, wallLimit, memoryLimitKb,
                    languageDefinition);
        } catch (NotFoundException e) {
            log.error("Docker resource is unavailable for image={}", languageDefinition.getImage(), e);
            return systemFailure(new ArrayList<>(), "Required Docker image is unavailable: "
                    + languageDefinition.getImage());
        } catch (RunnerUnavailableException e) {
            log.error("oj-runner is unavailable: {}", e.getMessage());
            return systemFailure(new ArrayList<>(), e.getMessage());
        } catch (Exception e) {
            log.error("Docker sandbox execution failed for language={}", languageDefinition.getLanguage().getValue(), e);
            return systemFailure(new ArrayList<>(), "Docker sandbox execution failed");
        } finally {
            removeContainer(dockerClient, runContainerId);
            removeContainer(dockerClient, compileContainerId);
            closeDockerClient(dockerClient);
            deleteWorkingDirectory(sourceFile);
        }
    }

    /**
     * 启动时清理：服务在请求处理中途被杀掉（重启、部署）时，编译或运行容器会留下来一直占着资源。
     */
    @PostConstruct
    void removeLeftoversOnStart() {
        if (removeLeftoverContainersOnStart) {
            removeLeftoverContainers();
        }
    }

    /**
     * 删掉所有带本服务标签的容器（包括已停止的）
     *
     * @return 删掉的个数
     */
    public int removeLeftoverContainers() {
        DockerClient dockerClient = null;
        int removed = 0;
        try {
            dockerClient = createDockerClient();
            List<Container> containers = dockerClient.listContainersCmd()
                    .withShowAll(true)
                    .withLabelFilter(Collections.singletonList(CONTAINER_LABEL))
                    .exec();
            for (Container container : containers) {
                if (removeContainer(dockerClient, container.getId())) {
                    removed++;
                }
            }
            if (removed > 0) {
                log.warn("Removed {} leftover sandbox containers", removed);
            }
        } catch (Exception e) {
            log.warn("Failed to remove leftover sandbox containers", e);
        } finally {
            closeDockerClient(dockerClient);
        }
        return removed;
    }

    /**
     * 请求里的时间上限，没带时用默认值，最多 MAX_TIME_LIMIT_MILLIS
     */
    static long timeLimitOf(ExecuteCodeRequest request) {
        Long requested = request.getTimeLimit();
        if (requested == null || requested <= 0L) {
            return DEFAULT_TIME_LIMIT_MILLIS;
        }
        return Math.min(requested, MAX_TIME_LIMIT_MILLIS);
    }

    /**
     * 请求里的内存上限（KB），没带时用默认值，夹在 MIN_MEMORY_LIMIT_KB 和 MAX_MEMORY_LIMIT_KB 之间
     */
    static long memoryLimitOf(ExecuteCodeRequest request) {
        Long requested = request.getMemoryLimit();
        if (requested == null || requested <= 0L) {
            return DEFAULT_MEMORY_LIMIT_KB;
        }
        return Math.max(MIN_MEMORY_LIMIT_KB, Math.min(requested, MAX_MEMORY_LIMIT_KB));
    }

    /**
     * 墙钟上限：CPU 上限的两倍再加 1 秒，只用来掐断睡眠、死等的程序
     */
    static long wallLimitOf(long timeLimit) {
        return timeLimit * 2L + 1_000L;
    }

    /**
     * 每个用例一行 JSON，输出和标准错误是 base64（约 4/3 倍），再留些余量
     */
    static int runnerOutputLimit(int caseCount) {
        long raw = TOTAL_OUTPUT_LIMIT_BYTES + (long) caseCount * (STDERR_LIMIT_BYTES + 512L);
        return (int) Math.min(Integer.MAX_VALUE - 8L, raw * 4L / 3L + 64L * 1024L);
    }

    static String[] runnerCommand(DockerLanguageDefinition languageDefinition, int caseCount,
                                  long timeLimit, long wallLimit) {
        List<String> command = new ArrayList<>(Arrays.asList(
                CONTAINER_RUNNER_PATH,
                "--case-dir", CONTAINER_WORK_DIR + "/" + CASE_DIR_NAME,
                "--cases", String.valueOf(caseCount),
                "--cpu-ms", String.valueOf(timeLimit),
                "--wall-ms", String.valueOf(wallLimit),
                "--output-limit", String.valueOf(OUTPUT_LIMIT_BYTES),
                "--total-output-limit", String.valueOf(TOTAL_OUTPUT_LIMIT_BYTES),
                "--stderr-limit", String.valueOf(STDERR_LIMIT_BYTES),
                "--stack-kb", String.valueOf(STACK_LIMIT_KB),
                "--uid", String.valueOf(SANDBOX_UID),
                "--gid", String.valueOf(SANDBOX_GID),
                "--clean", "/tmp",
                "--kill-all",
                "--"));
        command.addAll(Arrays.asList(languageDefinition.getRunCommand(Collections.emptyList())));
        return command.toArray(new String[0]);
    }

    /**
     * 把 runner 的输出转成执行结果：第一个没通过的用例决定结论，时间和内存取所有用例的最大值。
     */
    static SandboxExecutionResult toExecutionResult(DockerCommandResult runnerResult, int caseCount,
                                                    long timeLimit, long wallLimit, long memoryLimitKb,
                                                    DockerLanguageDefinition languageDefinition) {
        if (runnerResult.isTimedOut()) {
            return systemFailure(new ArrayList<>(), "oj-runner did not finish in time");
        }
        List<RunnerCaseResult> results;
        try {
            results = RunnerOutputParser.parse(runnerResult.getStandardOutputBytes());
        } catch (IllegalArgumentException e) {
            return systemFailure(new ArrayList<>(), e.getMessage());
        }
        if (runnerResult.getExitCode() == null || runnerResult.getExitCode() != 0L) {
            return systemFailure(new ArrayList<>(), "oj-runner failed (exit " + runnerResult.getExitCode() + ")"
                    + (StrUtil.isBlank(runnerResult.getStandardError()) ? "" : ": "
                    + runnerResult.getStandardError().trim()));
        }

        List<String> outputs = new ArrayList<>();
        long maxMemoryKb = 0L;
        long maxTimeMillis = 0L;
        String sourceFileName = languageDefinition.getSourceFileName();
        for (RunnerCaseResult result : results) {
            maxMemoryKb = Math.max(maxMemoryKb, result.getMemoryKb());
            maxTimeMillis = Math.max(maxTimeMillis, result.getCpuMillis());
            switch (result.getStatus()) {
                case OK:
                    outputs.add(result.getStandardOutput());
                    continue;
                case SE:
                    return systemFailure(outputs, result.getStandardError());
                case TLE:
                    outputs.add(result.getStandardOutput());
                    return runtimeFailure(outputs, "Time Limit Exceeded",
                            timeLimitDetail(result, timeLimit, wallLimit), sourceFileName, maxMemoryKb, maxTimeMillis);
                case MLE:
                    outputs.add(result.getStandardOutput());
                    return runtimeFailure(outputs, "Memory Limit Exceeded",
                            "Killed after using up the " + memoryLimitKb / 1024L + " MB memory limit",
                            sourceFileName, maxMemoryKb, maxTimeMillis);
                case OLE:
                    outputs.add(result.getStandardOutput());
                    return runtimeFailure(outputs, "Output Limit Exceeded",
                            "Standard output is limited to " + OUTPUT_LIMIT_BYTES / 1024 + " KB per case",
                            sourceFileName, maxMemoryKb, maxTimeMillis);
                default:
                    outputs.add(result.getStandardOutput());
                    return runtimeFailure(outputs, "Runtime Error", runtimeDiagnostic(result),
                            sourceFileName, maxMemoryKb, maxTimeMillis);
            }
        }
        if (results.size() < caseCount) {
            return systemFailure(outputs, "oj-runner stopped after " + results.size() + " of " + caseCount + " cases");
        }
        return SandboxExecutionResult.success(outputs, maxMemoryKb, maxTimeMillis);
    }

    private static String timeLimitDetail(RunnerCaseResult result, long timeLimit, long wallLimit) {
        if (result.getCpuMillis() > timeLimit) {
            return "CPU time exceeded " + timeLimit + " ms";
        }
        if (result.getWallMillis() >= wallLimit) {
            return "Wall time exceeded " + wallLimit + " ms while using little CPU (waiting or sleeping)";
        }
        return "CPU time exceeded " + timeLimit + " ms";
    }

    private static String runtimeDiagnostic(RunnerCaseResult result) {
        if (StrUtil.isNotBlank(result.getStandardError())) {
            return result.getStandardError();
        }
        if (StrUtil.isNotBlank(result.getStandardOutput())) {
            return result.getStandardOutput();
        }
        return DiagnosticSanitizer.exitCodeDiagnostic(result.shellExitCode(), result.getMemoryKb());
    }

    /**
     * 找 oj-runner：配置了 codesandbox.runner-path 就用它；没配时依次找 jar 所在目录的 runner/oj-runner
     * （部署包的布局）和工作目录下的 runner/build/oj-runner（本地 runner/build.sh 的产物）。
     */
    private Path resolveRunner() {
        List<Path> candidates = new ArrayList<>();
        if (StrUtil.isNotBlank(runnerPath)) {
            candidates.add(Paths.get(System.getProperty("user.dir")).resolve(runnerPath));
        } else {
            File jarDirectory = new ApplicationHome(DockerExecutionEngine.class).getDir();
            if (jarDirectory != null) {
                candidates.add(jarDirectory.toPath().resolve("runner").resolve("oj-runner"));
            }
            candidates.add(Paths.get(System.getProperty("user.dir"), "runner", "build", "oj-runner"));
        }
        for (Path path : candidates) {
            if (Files.isRegularFile(path) && Files.isExecutable(path)) {
                try {
                    // 挂载在建容器时解析，提前解析掉 current 这类软链接
                    return path.toRealPath();
                } catch (IOException e) {
                    throw new RunnerUnavailableException("oj-runner path cannot be resolved: " + path);
                }
            }
        }
        throw new RunnerUnavailableException("oj-runner is missing or not executable: " + candidates);
    }

    /**
     * 将源代码写入本次请求的唯一工作目录。目录和文件对所有人可读：用户程序以 nobody 身份运行，
     * 而服务的 umask（0027）默认不给其他人读权限。
     *
     * @param code           用户源代码
     * @param sourceFileName 语言要求的源文件名
     * @return 已写入的源文件
     */
    private File saveSourceCode(String code, String sourceFileName) {
        String workingRootPath = System.getProperty("user.dir") + File.separator + WORK_DIR_NAME;
        String workingDirectoryPath = workingRootPath + File.separator + java.util.UUID.randomUUID();
        String sourceFilePath = workingDirectoryPath + File.separator + sourceFileName;
        File sourceFile = FileUtil.writeString(code == null ? "" : code, sourceFilePath, StandardCharsets.UTF_8);
        makeReadable(sourceFile.getParentFile().toPath(), "rwxr-xr-x");
        makeReadable(sourceFile.toPath(), "rw-r--r--");
        return sourceFile;
    }

    /**
     * 每个用例写成 .cases/&lt;i&gt;.in；有追加参数时再写 .cases/&lt;i&gt;.args（每个参数后跟一个 \0）。
     * 写进文件以后请求里的输入就用不着了，清掉：用例输入最多十几 MB（Java 8 的字符串还要翻倍），
     * 运行阶段可能要几十秒，不能一直占着堆。
     */
    private void writeCases(File workingDirectory, List<ExecuteCaseRequest> cases) throws IOException {
        Path caseDirectory = workingDirectory.toPath().resolve(CASE_DIR_NAME);
        Files.createDirectories(caseDirectory);
        makeReadable(caseDirectory, "rwxr-xr-x");
        for (int index = 0; index < cases.size(); index++) {
            ExecuteCaseRequest executeCase = cases.get(index);
            Path inputFile = caseDirectory.resolve(index + ".in");
            if (executeCase.getInputFile() != null) {
                // v2 接口：缓存里的输入直接复制过来，不读进内存
                Files.copy(executeCase.getInputFile(), inputFile, StandardCopyOption.REPLACE_EXISTING);
            } else {
                String input = executeCase.getInput() == null ? "" : executeCase.getInput();
                Files.write(inputFile, input.getBytes(StandardCharsets.UTF_8));
            }
            makeReadable(inputFile, "rw-r--r--");
            List<String> args = executeCase.getArgs();
            if (args != null && !args.isEmpty()) {
                StringBuilder joined = new StringBuilder();
                for (String arg : args) {
                    joined.append(arg).append('\0');
                }
                Path argsFile = caseDirectory.resolve(index + ".args");
                Files.write(argsFile, joined.toString().getBytes(StandardCharsets.UTF_8));
                makeReadable(argsFile, "rw-r--r--");
            }
            executeCase.setInput(null);
            executeCase.setArgs(null);
            executeCase.setInputFile(null);
        }
    }

    private static void makeReadable(Path path, String permissions) {
        try {
            Files.setPosixFilePermissions(path, PosixFilePermissions.fromString(permissions));
        } catch (UnsupportedOperationException | IOException e) {
            log.debug("Unable to set permissions on {}", path, e);
        }
    }

    /**
     * 根据环境变量或本机平台选择 Docker 连接地址。
     *
     * @return Docker 客户端
     */
    private DockerClient createDockerClient() {
        String dockerHost = System.getenv("DOCKER_HOST");
        if (StrUtil.isBlank(dockerHost)) {
            File dockerSocket = new File("/var/run/docker.sock");
            if (dockerSocket.exists() && dockerSocket.canRead()) {
                System.setProperty("DOCKER_HOST", "unix:///var/run/docker.sock");
                log.info("Using Docker Unix socket");
            } else {
                String windowsHost = "tcp://host.docker.internal:2375";
                System.setProperty("DOCKER_HOST", windowsHost);
                log.info("Using Windows/WSL Docker endpoint: {}", windowsHost);
            }
        }
        return DockerClientBuilder.getInstance().build();
    }

    /**
     * 创建带资源、网络和文件系统限制的执行容器。
     *
     * <p>运行容器（传了 runner）去掉全部能力，只留 runner 降权和清理进程要用的 SETUID、SETGID、KILL。
     *
     * @param dockerClient       Docker 客户端
     * @param workingDirectory   本次请求的工作目录
     * @param languageDefinition 语言执行定义
     * @param accessMode         工作目录挂载权限
     * @param cpuLimit           容器 CPU 上限（纳秒）；编译容器与运行容器使用不同配额
     * @param memoryBytes        容器内存上限（字节，不给交换空间）；/tmp 的 tmpfs 也算在里面
     * @param runner             宿主机上的 oj-runner，编译容器传 null
     * @return 容器 ID
     */
    private String createContainer(DockerClient dockerClient, File workingDirectory,
                                   DockerLanguageDefinition languageDefinition, AccessMode accessMode,
                                   long cpuLimit, long memoryBytes, Path runner) {
        Map<String, String> tmpfs = new HashMap<>();
        tmpfs.put("/tmp", "rw,nosuid,nodev,size=128m,mode=1777");
        HostConfig hostConfig = HostConfig.newHostConfig()
                .withMemory(memoryBytes)
                .withMemorySwap(memoryBytes)
                .withNanoCPUs(cpuLimit)
                .withPidsLimit(PID_LIMIT)
                .withReadonlyRootfs(true)
                .withTmpFs(tmpfs);

        List<Bind> binds = new ArrayList<>();
        binds.add(new Bind(workingDirectory.getAbsolutePath(), new Volume(CONTAINER_WORK_DIR), accessMode));
        // 编译阶段挂载持久化缓存卷（如 Go 的 GOCACHE），使编译器产物跨提交复用；运行容器不挂载。
        if (runner == null && languageDefinition.getCompileCacheVolume() != null) {
            binds.add(new Bind(languageDefinition.getCompileCacheVolumeName(),
                    new Volume(languageDefinition.getCompileCacheVolumePath()), AccessMode.rw));
        }
        hostConfig.withOomScoreAdj(runner == null ? COMPILE_OOM_SCORE_ADJ : RUN_OOM_SCORE_ADJ);
        if (runner != null) {
            binds.add(new Bind(runner.toString(), new Volume(CONTAINER_RUNNER_PATH), AccessMode.ro));
            hostConfig.withCapDrop(Capability.ALL)
                    .withCapAdd(Capability.SETUID, Capability.SETGID, Capability.KILL);
        }
        hostConfig.withBinds(binds);

        CreateContainerResponse response = dockerClient.createContainerCmd(languageDefinition.getImage())
                .withLabels(Collections.singletonMap(CONTAINER_LABEL, "true"))
                .withHostConfig(hostConfig)
                .withNetworkDisabled(true)
                .withWorkingDir(CONTAINER_WORK_DIR)
                .withEntrypoint("/bin/sleep")
                .withCmd("2147483647")
                .withEnv(languageDefinition.getEnvironment())
                .withTty(false)
                .exec();
        log.debug("Docker container created: {}", response.getId());
        return response.getId();
    }

    /**
     * 在容器中执行一条命令，收集输出和墙钟耗时。
     *
     * @param dockerClient  Docker 客户端
     * @param containerId   容器 ID
     * @param command       执行命令
     * @param user          执行身份，null 表示镜像默认用户
     * @param timeoutMillis 最长等待时间
     * @param outputLimit   标准输出、标准错误各自最多保留的字节数
     * @return 命令执行结果
     * @throws InterruptedException 等待命令时线程被中断
     * @throws IOException          关闭输出回调或转换输出失败
     */
    private DockerCommandResult executeCommand(DockerClient dockerClient, String containerId, String[] command,
                                               String user, long timeoutMillis, int outputLimit)
            throws InterruptedException, IOException {
        ExecCreateCmd createCmd = dockerClient.execCreateCmd(containerId)
                .withCmd(command)
                .withAttachStdout(true)
                .withAttachStderr(true);
        if (user != null) {
            createCmd.withUser(user);
        }
        ExecCreateCmdResponse exec = createCmd.exec();

        LimitedByteArrayOutputStream stdout = new LimitedByteArrayOutputStream(outputLimit);
        LimitedByteArrayOutputStream stderr = new LimitedByteArrayOutputStream(outputLimit);
        ExecStartResultCallback callback = new ExecStartResultCallback(stdout, stderr);
        long startedAt = System.nanoTime();
        boolean completed;
        try {
            completed = dockerClient.execStartCmd(exec.getId())
                    .exec(callback)
                    .awaitCompletion(timeoutMillis, TimeUnit.MILLISECONDS);
        } finally {
            callback.close();
        }
        long timeMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - startedAt);
        boolean truncated = stdout.isTruncated() || stderr.isTruncated();
        if (!completed) {
            return new DockerCommandResult(null, stdout.toByteArray(), toUtf8(stderr), timeMillis, true, truncated);
        }
        Long exitCode = waitForExitCode(dockerClient, exec.getId());
        return new DockerCommandResult(exitCode, stdout.toByteArray(), toUtf8(stderr), timeMillis, false, truncated);
    }

    /**
     * 等 Docker 把命令标记为结束再读退出码；等不到返回 null
     */
    private static Long waitForExitCode(DockerClient dockerClient, String execId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(EXIT_CODE_WAIT_MILLIS);
        for (;;) {
            InspectExecResponse inspect = dockerClient.inspectExecCmd(execId).exec();
            if (!Boolean.TRUE.equals(inspect.isRunning()) && inspect.getExitCodeLong() != null) {
                return inspect.getExitCodeLong();
            }
            if (System.nanoTime() > deadline) {
                log.warn("Docker did not record the exit code of exec {} within {} ms", execId, EXIT_CODE_WAIT_MILLIS);
                return null;
            }
            Thread.sleep(10L);
        }
    }

    private SandboxExecutionResult compileFailure(String diagnostic, DockerLanguageDefinition languageDefinition,
                                                  long timeMillis) {
        return SandboxExecutionResult.failure(
                SandboxFailureType.COMPILE_ERROR,
                new ArrayList<>(),
                DiagnosticSanitizer.format("Compile Error", diagnostic, languageDefinition.getSourceFileName()),
                0L,
                timeMillis
        );
    }

    private static SandboxExecutionResult runtimeFailure(List<String> outputs, String errorType, String diagnostic,
                                                         String sourceFileName, long memoryKb, long timeMillis) {
        return SandboxExecutionResult.failure(
                SandboxFailureType.RUNTIME_ERROR,
                outputs,
                DiagnosticSanitizer.format(errorType, diagnostic, sourceFileName),
                memoryKb,
                timeMillis
        );
    }

    private static SandboxExecutionResult systemFailure(List<String> outputs, String diagnostic) {
        return SandboxExecutionResult.failure(
                SandboxFailureType.SYSTEM_ERROR,
                outputs,
                "System Error\n" + diagnostic,
                0L,
                0L
        );
    }

    private String compileDiagnostic(DockerCommandResult result) {
        if (StrUtil.isNotBlank(result.getStandardError())) {
            return result.getStandardError();
        }
        if (StrUtil.isNotBlank(result.getStandardOutput())) {
            return result.getStandardOutput();
        }
        return "Compiler exited with code " + result.getExitCode();
    }

    private String toUtf8(ByteArrayOutputStream outputStream) throws IOException {
        return outputStream.toString(StandardCharsets.UTF_8.name());
    }

    private boolean removeContainer(DockerClient dockerClient, String containerId) {
        if (dockerClient == null || containerId == null) {
            return false;
        }
        try {
            dockerClient.removeContainerCmd(containerId).withForce(true).exec();
            return true;
        } catch (Exception e) {
            log.warn("Failed to remove Docker container: {}", containerId, e);
            return false;
        }
    }

    private void closeDockerClient(DockerClient dockerClient) {
        if (dockerClient == null) {
            return;
        }
        try {
            dockerClient.close();
        } catch (Exception e) {
            log.warn("Failed to close Docker client", e);
        }
    }

    private void deleteWorkingDirectory(File sourceFile) {
        if (sourceFile == null || sourceFile.getParentFile() == null) {
            return;
        }
        try {
            if (!FileUtil.del(sourceFile.getParentFile())) {
                log.warn("Failed to delete sandbox working directory: {}", sourceFile.getParent());
            }
        } catch (Exception e) {
            log.warn("Failed to delete sandbox working directory: {}", sourceFile.getParent(), e);
        }
    }

    /**
     * 宿主机上找不到可执行的 oj-runner（没构建、路径配错）
     */
    static final class RunnerUnavailableException extends RuntimeException {

        RunnerUnavailableException(String message) {
            super(message);
        }
    }
}
