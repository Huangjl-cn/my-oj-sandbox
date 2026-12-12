# AGENTS.md

本文件是 AI 编码助手在本仓库工作的说明，也是项目开发约定的唯一来源（CLAUDE.md 只引用本文件）。面向人的介绍和快速开始见 README.md。

## 项目概述

多语言代码执行沙箱，为 [my-oj-backend](https://github.com/Huangjl-cn/my-oj-backend) 提供隔离的编译和执行能力。Java 8 + Spring Boot 2.7 + Maven，通过 docker-java 调用本机 Docker。接口约定（请求、响应、状态码、单位、401 格式）见 my-oj-backend 的 `docs/sandbox-contract.md`，改接口时两个仓库同时修改。

沙箱只负责编译、执行和收集原始输出：不理解 OJ 的值类型，不接收预期答案，不做判题。

## 目录结构

- `src/main/java/com/hjl/ojcodesandbox/`：
  - `controller/`：HTTP 接口（`/health`、`/executeCode`、`/v2/executeCode`）和同时处理的执行请求数上限 `ExecutionLimitFilter`（排在验签之前，超了 503，两个执行接口一起算）；
  - `sandbox/cache`：用例输入的缓存 `CaseInputCache`（v2 接口：按标准输入的 SHA-256 存在磁盘上，判题请求只带指纹，缺的回 409 让后端补发，规则见后端仓库的 `docs/sandbox-contract.md`）；
  - `auth/`：ECDSA 请求签名验签过滤器 `SandboxAuthFilter`；
  - `model/`：请求、响应和枚举；
  - `sandbox/dispatch`：分发器和语言注册表；`sandbox/docker`：执行引擎；`sandbox/language`：各语言实现；`sandbox/result`：结果模型、诊断清洗、响应工厂；
  - 根包的 `CodeSandbox` 是沙箱契约；`sandbox/runner` 解析 oj-runner 的输出。
- `runner/`：`oj-runner.c`（在运行容器里依次跑用例、计时、计内存、判超限，设计见 `docs/oj-runner.md`）和 `build.sh`（静态编译到 `runner/build/oj-runner`，已 gitignore）。
- `deploy/`：打包、镜像准备和安装脚本；`deploy/docker/<语言>/` 是五种语言镜像的构建目录，各带判题读写库（链表、二叉树等，C++ 的还管所有类型的读写），另有 Java 的 AOT 训练程序、Go 编译缓存的预热程序，说明见 `docs/sandbox-images.md`。
- `docs/`：只写现在的做法。改了代码就同步改文档，过时的直接删掉，以前的方案和数据看 git 历史，不在文档里留旧版本。
- `tmpCode/`：运行时临时目录，已 gitignore，不要往里放文件。

## 常用命令

```bash
bash deploy/prepare-sandbox-images.sh   # 准备五种语言镜像（首次），已存在的跳过
bash runner/build.sh                    # 构建 oj-runner（运行用例必需）：有能静态链接的 gcc 就直接编，否则用 gcc 镜像
mvn spring-boot:run                     # 本地运行：pom 自动激活 dev profile，127.0.0.1:8100
mvn test                                # 单元测试，不需要 Docker
RUN_DOCKER_TESTS=true mvn test -Dtest=DockerSandboxIntegrationTest   # Docker 集成测试，需要 Docker、五个镜像和 oj-runner
mvn clean package                       # 构建 jar
bash deploy/package-oj-sandbox.sh       # 生成离线部署包 deploy/oj-sandbox/（Linux x86_64）
```

- 需要 JDK 8（不能用 JDK 21 及以上，pom 固定的 Lombok 1.18.28 不支持）、Maven 3.6+、Linux 或 WSL2 上的 Docker。
- IDE 里运行时加 VM 参数 `-Dspring.profiles.active=dev`；`application.yml` 不设默认 profile。
- `DOCKER_HOST` 只能指向与本进程共享文件系统的 daemon：代码目录是从本机挂载进容器的。

## 配置

- `application-dev.yml`：内置**开发专用**公钥（key-id `sandbox-key-dev-2026`，对应私钥已公开，与 my-oj-backend 的 dev 私钥配对），默认只监听 127.0.0.1（`SERVER_ADDRESS` 可覆盖）。
- `application-prod.yml`：生产公钥（key-id `sandbox-key-prod-2026`）。公钥不是秘密，可以入库；轮换需要重新打包部署。
- 服务器上由 systemd 环境文件设置 `SPRING_PROFILES_ACTIVE=prod`（见 `deploy/install-oj-sandbox.sh`）。
- 资源限制（内存、CPU、PID、编译超时、输出大小、栈大小、运行时降到的 nobody 身份）是 `DockerExecutionEngine` 中的常量，全语言统一。每个用例的 CPU 时间上限来自请求的 `timeLimit`（不传 8000ms，最多 10000ms），墙钟上限是它的两倍加 1 秒。运行容器的内存上限来自请求的 `memoryLimit`（KB，不传 256MB，夹在 64MB 到 256MB 之间），编译容器固定 512MB；编译容器的 `oom_score_adj` 是 1000（机器内存不够时内核先杀编译器）；运行容器是 -1000（Docker 把它用在 1 号进程和 `docker exec` 起的 runner 上），用户程序由 runner 设成 1000，是容器里唯一会被 OOM 杀掉的。用户程序被杀以后内存过一会儿才还回来，runner 先等容器的用量降下来（`wait_for_memory_release`）再读 OOM 计数、写结果；以前 runner 和 1 号进程是 0，这期间 runner 再申请内存会让内核杀掉其中一个，结果丢失、判成系统错误。Java 运行时的堆上限是容器内存的 60%（`-XX:MaxRAMPercentage`）。
- 同一时间最多编译 2 份代码（`CompileSlots`，直接 include nlohmann/json 的 C++ 代码占满 2 份），等名额最多 30 秒，等不到返回系统错误。后端的调用超时必须大于“等名额上限 + 编译超时 + 用例数 × (墙钟上限 + 1 秒)”。
- 同时处理的执行请求最多 `codesandbox.max-concurrent-requests` 个（默认 4），多出来的返回 503、不读请求体；后端把 503 当作沙箱暂时没结果，提交退回排队。
- 用例输入的缓存：目录 `codesandbox.case-cache.dir`（环境变量 `CODESANDBOX_CASE_CACHE_DIR`，留空用工作目录下的 `case-cache`，服务器上是 `/var/lib/oj-code-sandbox/case-cache`，在磁盘上；不放 `/tmp`：服务开了 `PrivateTmp`，重启就清空，服务器的 `/tmp` 还是内存盘），总量上限 `codesandbox.case-cache.max-bytes`（默认 256MB，超了按最后用到的时间删最旧的，删到九成）。缓存里的文件直接复制成用例的输入（`DockerExecutionEngine.writeCases`），不读进内存。
- 生产 profile 启动时删掉带 `oj-code-sandbox` 标签的容器（上次异常退出时留下的，`codesandbox.remove-leftover-containers`）；本机开发和测试不开。
- `codesandbox.runner-path`（环境变量 `CODESANDBOX_RUNNER_PATH`）：宿主机上 oj-runner 的路径。留空时先找 jar 所在目录的 `runner/oj-runner`（部署包的布局），再找工作目录下的 `runner/build/oj-runner`。
- 镜像名称和版本写在多处，修改时按 `docs/sandbox-images.md` 的“更新规则”同步；`deploy/docker/<目录>/` 下的内容变了就把镜像标签的 `r` 号加一。

## 测试

- JUnit 5（`spring-boot-starter-test`）。测试类命名 `*Test`，方法名描述被测行为，例如 `passesDiagnosticTimeAndMemoryThrough`。
- 加载 Spring 上下文的测试加 `@ActiveProfiles("dev")`。
- 依赖 Docker 的测试必须用 `@EnabledIfEnvironmentVariable(named = "RUN_DOCKER_TESTS", matches = "true")` 控制，保证 `mvn test` 在没有 Docker 的机器上通过。
- 改动进程执行、挂载、网络、资源限制或鉴权时，补充回归测试；runner 的行为（输入、计时、计内存、超限、清理、降权）只能靠 Docker 集成测试验证。
- 部署（`.github/workflows/deploy.yml`）：合进 master 后打离线部署包，`production` 环境批准后交给服务器上的 `deploy.sh sandbox`（在 my-oj-backend 仓库），见 `docs/server-deployment.md`。仓库公开，Actions 日志所有人可见，工作流里不打印任何秘密和服务器信息。
- CI（`.github/workflows/ci.yml`）有两个任务：`check` 跑编译和单元测试；`docker` 构建 oj-runner、准备五种语言镜像，跑 Docker 集成测试，并在日志里打印各语言空程序的 CPU 时间和内存（`[baseline]`），作为后端语言补偿的依据。
- `SandboxAuthFilterTest` 使用固定的开发密钥对，用来同时验证两个仓库的开发配置配对，不要换成临时生成的密钥。

## 编码约定

- 四空格缩进，UTF-8，左花括号不换行；包名小写，类名 PascalCase，方法和字段 camelCase，常量 UPPER_SNAKE_CASE。
- Lombok 用于日志和模型样板代码。没有配置格式化工具，保持与周围代码一致，不做无关的格式调整。
- 协议常量（签名请求头名、`/health`）和判题相关的执行细节留在代码里；与机器有关的值（端口、监听地址、密钥）放在 profile 配置或环境变量中。

## 安全

- 仓库里只允许出现开发专用的凭据，并注释标明；沙箱本身只持有公钥。
- 不提交机器相关的 Docker 地址；不通过未加密的 TCP 端口暴露 Docker daemon。
- 验签（`SandboxAuthFilter`）先查请求头（缺头、key-id 不对、时间戳过期直接 401），再读请求体：最多 40MB（`MAX_BODY_BYTES`，超了 413），有 Content-Length 时按长度一次读完；摘要按收到的原始字节算。没签名的人发不出能读进内存的请求。
- 大的数据不多复制：交给 `@RequestBody` 的请求体读完就放掉；用例写进文件后清掉请求里的输入；runner 的输出在字节上逐行流式解析，base64 直接解成字节（`RunnerOutputParser`）。沙箱的堆只有 192MB，Java 8 的字符串是字节数的两倍。
- 进程执行、挂载、网络和资源限制的改动都属于安全敏感改动，需要说明影响并补测试。

## 提交与合并请求

- 提交信息用中文约定式提交：`<类型>(<范围>): <说明>`，类型如 feat、fix、docs、test、refactor、build、chore。
- 合并请求说明行为变化和验证命令；接口有变化时附请求和响应示例，并同步更新 my-oj-backend 的 `docs/sandbox-contract.md`；写明对 Docker 镜像或配置的影响。
