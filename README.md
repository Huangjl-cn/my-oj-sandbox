<div align="center">

# OJ Code Sandbox

**在 Docker 容器里隔离编译、运行用户代码的多语言判题沙箱**

接收代码和测试用例，返回每个用例的输出、CPU 时间和内存峰值，为在线判题系统 [MyOJ](https://github.com/Huangjl-cn/my-oj-backend) 提供安全的代码执行能力。

[![CI](https://github.com/Huangjl-cn/my-oj-sandbox/actions/workflows/ci.yml/badge.svg)](https://github.com/Huangjl-cn/my-oj-sandbox/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-8-orange)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-2.7.14-6db33f)
![Docker](https://img.shields.io/badge/Docker-required-2496ed)
[![License](https://img.shields.io/badge/License-MIT-lightgrey)](./LICENSE)

[功能](#功能特性) · [快速开始](#快速开始) · [调用示例](#调用示例) · [判题读写库](#判题读写库) · [部署](#生产部署) · [文档](#更多文档)

</div>

---

## 目录

- [在 MyOJ 中的位置](#在-myoj-中的位置)
- [功能特性](#功能特性)
- [支持的语言](#支持的语言)
- [判题读写库](#判题读写库)
- [性能](#性能)
- [架构](#架构)
- [技术栈](#技术栈)
- [快速开始](#快速开始)
- [配置](#配置)
- [测试](#测试)
- [生产部署](#生产部署)
- [项目结构](#项目结构)
- [相关仓库](#相关仓库)
- [更多文档](#更多文档)

## 在 MyOJ 中的位置

```mermaid
flowchart LR
    U["浏览器"] --> F["my-oj-frontend"]
    F --> B["my-oj-backend<br/>排队、比较结果"]
    B -- "ECDSA 签名请求" --> S["oj-code-sandbox（本仓库）"]
    S --> C1["编译容器"]
    S --> C2["运行容器 + oj-runner"]
```

沙箱只负责编译、执行和收集原始输出：不理解题目的值类型，不接收预期答案，判题（比较输出、时间和内存判定）都在后端做。

## 功能特性

- **五种语言**：Java、C++、Go、Python、JavaScript，每种语言声明自己的镜像和编译、运行命令；资源限制全局统一。
- **容器隔离**：编译和运行都在容器里，禁用网络、根文件系统只读、运行阶段代码目录只读，限制内存、CPU 和进程数；运行容器去掉全部能力，只留 runner 要用的三项，用户程序以 nobody 身份运行。
- **oj-runner 执行和计量**：一个运行容器、一次 `docker exec` 跑完所有用例；时间按 CPU 时间、内存按常驻内存峰值，超时、内存超限、输出超限各自判定；用例之间清掉残留进程和 `/tmp`（见 [oj-runner](./docs/oj-runner.md)）。
- **判题读写库**：每种语言的镜像里都有，提供和 LeetCode 一样的链表 `ListNode`、二叉树 `TreeNode`；C++ 还用它读写所有类型，不用每次编译 JSON 库（见[判题读写库](#判题读写库)）。
- **编译和启动提速**：C++ 预编译读写库和 `bits/stdc++.h`，Java 用 JDK 25 的 AOT 缓存，Python 预编译标准库，Go 预热编译缓存（见[性能](#性能)）。
- **保护服务器内存**：同一时间最多编译 2 份代码，重的（直接 include nlohmann/json 的 C++）单独编译；重启时清掉上次没删的容器。
- **请求签名鉴权**：请求头带 key-id、时间戳、nonce、签名，防伪造、防重放（±300s 时间窗 + nonce 去重）；沙箱只持有公钥。
- **诊断清洗**：`DiagnosticSanitizer` 把编译器和运行时的原始输出整理成精简的诊断，没有输出时按退出码兜底。
- **好扩展**：`CodeSandboxRegistry` + 分发器按语言路由，加一种语言就是加一个 `@Component` 类和一个镜像目录。

## 支持的语言

| 语言 | 版本 | 镜像（`deploy/docker/<目录>` 本地构建） | 编译 | 运行 |
|---|---|---|---|---|
| C++ | GCC 15，C++17 | `oj-code-sandbox/cpp:gcc15-r2` | `g++ -O2`（预编译头、判题读写库） | `./main` |
| Java | Temurin 25 | `oj-code-sandbox/java:temurin25-r2` | `javac`（AOT 缓存） | `java`（AOT 缓存） |
| Python | 3.14 | `oj-code-sandbox/python:3.14-r2` | `py_compile`（只检查语法） | `python` |
| Go | 1.25 | `oj-code-sandbox/go:1.25-r1` | `go build`（编译缓存卷 `oj-gocache`） | `./main` |
| JavaScript | Node.js 24 | `oj-code-sandbox/node:24-r1` | `node --check`（只检查语法） | `node` |

镜像的基础镜像都按 digest 固定，详见[沙箱 Docker 镜像](./docs/sandbox-images.md)。

## 判题读写库

用例里链表写成 `[1,2,3]`，二叉树和 LeetCode 一样按层序写成 `[1,null,2,3]`，空的都是 `[]`。每种语言的读写库负责和节点互相转换：

| 语言 | 引入 | 读一行 | 写答案 |
|---|---|---|---|
| C++ | `#include <oj/tree.hpp>` | `TreeNode* root = oj::read<TreeNode*>();` | `oj::write(answer);` |
| Java | `import oj.io.*;` | `Json.gson().fromJson(line, TreeNode.class)` | `Json.gson().toJson(answer, TreeNode.class)` |
| Python | `from oj import TreeNode` | `TreeNode.from_list(json.loads(input()))` | `json.dumps(TreeNode.to_list(answer))` |
| JavaScript | `const { TreeNode } = require("oj");` | `TreeNode.fromArray(JSON.parse(line))` | `JSON.stringify(TreeNode.toArray(answer))` |
| Go | `import "oj"` | `oj.UnmarshalTree(line, &root)` | `oj.MarshalTree(answer)` |

链表把 `TreeNode` 换成 `ListNode`、`Tree` 换成 `List`。C++ 的 `oj::read` / `oj::write` 支持所有类型，数组、可空值、对象由元素类型自动组合，输出和 nlohmann/json 一字不差：

```cpp
#include <oj/io.hpp>

using namespace std;

int main() {
    vector<int> nums = oj::read<vector<int>>();
    int target = oj::read<int>();
    vector<int> answer = {0, 1};
    oj::write(answer);   // [0,1]
}
```

后端会按题目自动生成这样的初始代码，一般不用自己写。以后加新的数据结构，就是给五个镜像的读写库各加一份，见[沙箱 Docker 镜像](./docs/sandbox-images.md)。

## 性能

在 2 vCPU、1.6GB 内存的服务器上（测的时候的配置，现在是 4GB），用同样的容器参数测「两数之和」（19 个用例，最大的输入 4.8MB）：

| | 改进前 | 现在 |
|---|---|---|
| C++ 编译（按模板写） | 8.4 秒 / 266MB | 约 1.3 秒 / 55～58MB |
| C++ 编译（自己写 `bits/stdc++.h`） | 3.0 秒 / 179MB | 约 1.2～1.4 秒 / 55～58MB |
| Java 编译 / 每个小用例 | 3.0 秒 / 506ms | 1.0 秒 / 141ms |
| Python 每个小用例 | 272ms | 72ms |
| Go 编译 | 1.6 秒 | 1.0 秒 |

## 架构

```mermaid
flowchart LR
    A["oj-backend<br/>ECDSA 签名请求"] --> B["SandboxAuthFilter<br/>验签 / 时间窗 / nonce 去重"]
    B --> C["DockerCodeSandboxDispatcher<br/>按语言路由"]
    C --> D["DockerExecutionEngine<br/>容器生命周期、编译名额"]
    D --> E["编译阶段<br/>javac / g++ / go build / py_compile / node --check"]
    E --> F["运行阶段<br/>oj-runner 依次跑完所有用例<br/>标准输入、CPU 时间、内存峰值"]
    F --> G["SandboxResponseFactory<br/>聚合最大耗时 / 内存"]
    G --> H["响应返回<br/>输出 / 状态 / 耗时内存 / 诊断"]
```

- **语言适配**：`LanguageCodeSandbox` 接口 + `AbstractDockerCodeSandbox` 抽象基类 + 各语言 `DockerXxxCodeSandbox`，声明镜像、源码文件名、编译和运行命令、缓存卷与环境变量。
- **结果语义**：`ExecuteStatusEnum` 有四个值：1 执行成功、2 编译错误、3 运行错误（超时、输出超限也归在这里）、4 系统错误；`SandboxFailureType` 是内部的错误分类。
- **接口契约**：请求、响应、单位和错误格式见 my-oj-backend 的 [docs/sandbox-contract.md](https://github.com/Huangjl-cn/my-oj-backend/blob/master/docs/sandbox-contract.md)。

## 技术栈

| 技术 | 版本 | 用途 |
|------|------|------|
| Java | 1.8 | 开发语言 |
| Spring Boot | 2.7.14 | Web 框架 |
| docker-java | 3.3.0 | Docker API 客户端 |
| Hutool | 5.8.8 | 工具库 |
| Lombok | 1.18.28 | 样板代码生成 |
| Docker | - | 容器隔离执行 |
| C（oj-runner） | - | 在运行容器里执行用例、计时、计内存（静态编译） |

## 快速开始

**前置条件**：

- Linux，或 Windows 上的 **WSL2**（原生 Windows 连不上 Docker daemon；推荐用 IntelliJ IDEA 的远程开发连接 WSL2）。
- Docker，当前用户能读写 `/var/run/docker.sock`。`DOCKER_HOST` 只能指向与本进程共享文件系统的 daemon（代码目录是从本机挂载进容器的），远程 Docker 不可用。
- **JDK 8**（不能用 JDK 21 及以上：pom 固定的 Lombok 1.18.28 不支持）、Maven 3.6+。

```bash
# 1. 准备五种语言的镜像（首次执行；按 deploy/docker 下的 Dockerfile 本地构建，已存在的会跳过）
bash deploy/prepare-sandbox-images.sh

# 2. 启动服务（自动激活 dev profile，监听 127.0.0.1:8100）
mvn spring-boot:run
```

- **在 IDE 里运行**：加 VM 参数 `-Dspring.profiles.active=dev`。`application.yml` 不设默认 profile，不指定环境时服务不会启动。
- **开发配置已内置开发专用的签名公钥**，与 my-oj-backend 的 dev 私钥配对，不需要额外配置。这对开发密钥是公开的，所以 dev 默认只监听本机；后端在另一台机器上联调时设 `SERVER_ADDRESS=0.0.0.0`，并确保只在可信网络内访问。

### 调用示例

请求需要签名。下面用 openssl 和**开发专用私钥**（已公开，与 my-oj-backend 的 `application-dev.yml` 相同）在命令行生成签名：

```bash
DEV_PRIVATE_KEY='MEECAQAwEwYHKoZIzj0CAQYIKoZIzj0DAQcEJzAlAgEBBCA3g4tm7fJYlnSAbBjD7pU8exOMaXToOSfNkCuMzfmfDQ=='
BODY='{"code":"print(int(input()) + int(input()))","language":"python","timeLimit":1000,"cases":[{"input":"1\n2\n"}]}'

TS=$(date +%s%3N)                                                    # 毫秒时间戳
NONCE=$(openssl rand -base64 16 | tr '+/' '-_' | tr -d '=')           # 每个请求不同
HASH=$(printf '%s' "$BODY" | sha256sum | cut -d' ' -f1)
KEY_FILE=$(mktemp)
printf -- '-----BEGIN PRIVATE KEY-----\n%s\n-----END PRIVATE KEY-----\n' "$DEV_PRIVATE_KEY" > "$KEY_FILE"
SIGNATURE=$(printf '%s\n%s\n%s' "$TS" "$NONCE" "$HASH" | openssl dgst -sha256 -sign "$KEY_FILE" | base64 -w0)
rm -f "$KEY_FILE"

curl -X POST http://127.0.0.1:8100/executeCode \
  -H "Content-Type: application/json" \
  -H "X-Sandbox-Key-Id: sandbox-key-dev-2026" \
  -H "X-Sandbox-Timestamp: $TS" \
  -H "X-Sandbox-Nonce: $NONCE" \
  -H "X-Sandbox-Signature: $SIGNATURE" \
  --data-binary "$BODY"
```

返回 `"status":1` 和 `"outputList":["3"]` 即成功。签名协议见 my-oj-backend 的 [docs/sandbox-auth/README.md](https://github.com/Huangjl-cn/my-oj-backend/blob/master/docs/sandbox-auth/README.md)。

只想调试执行逻辑时，可以临时关闭鉴权启动，不要改 yml：`mvn spring-boot:run -Dspring-boot.run.arguments=--codesandbox.auth.enabled=false`。

## 配置

| 配置项 | 默认值 | 说明 |
|---|---|---|
| `server.port` | `8100` | 端口，环境变量 `SERVER_PORT` 可覆盖 |
| `server.address` | dev 为 `127.0.0.1` | dev 用的签名密钥是公开的，所以只监听本机；联调时设 `SERVER_ADDRESS=0.0.0.0` |
| `codesandbox.runner-path` | 空 | 宿主机上 oj-runner 的路径（`CODESANDBOX_RUNNER_PATH`）；留空时先找 jar 旁边的 `runner/oj-runner`，再找 `runner/build/oj-runner` |
| `codesandbox.auth.*` | 按 profile | 验签用的 key-id 和公钥；`codesandbox.auth.enabled=false` 只用于本地调试 |
| `codesandbox.remove-leftover-containers` | 生产 `true`，其他 `false` | 启动时删掉上次异常退出时留下的容器（只删本服务打了标签的） |
| `codesandbox.max-concurrent-requests` | `4` | 同时处理的执行请求最多几个，多出来的返回 503、不读请求体（`ExecutionLimitFilter`）；后端正常最多同时发 2 个 |

CPU、进程数、编译超时（30 秒）、同时编译的份数（2）、输出大小等资源限制是 `DockerExecutionEngine` 里的常量，全语言统一；每个用例的 CPU 时间上限来自请求的 `timeLimit`，运行容器的内存上限来自请求的 `memoryLimit`（不传 256MB，最多 256MB），编译容器 512MB。

## 测试

```bash
mvn test   # 单元测试，不需要 Docker

# Docker 集成测试默认跳过，需要 Docker 和上面五个镜像：
RUN_DOCKER_TESTS=true mvn test -Dtest=DockerSandboxIntegrationTest
```

## 生产部署

服务以 systemd 服务运行在宿主机上（`SPRING_PROFILES_ACTIVE=prod`），通过本机 Docker 执行用户代码。部署分三步：

```bash
# 1. 在 Linux x86_64 打包机上（WSL2 也可以）生成离线部署包 deploy/oj-sandbox/（含 jar、Java 8 运行时、安装脚本和镜像的构建目录）
bash deploy/package-oj-sandbox.sh

# 2. 上传到服务器的 my-oj 目录
scp -r deploy/oj-sandbox <用户>@<服务器>:/absolute/path/my-oj/

# 3. 在服务器上准备镜像并安装
cd /absolute/path/my-oj
sudo bash oj-sandbox/prepare-sandbox-images.sh
sudo bash oj-sandbox/install.sh
```

之后的更新由 GitHub Actions 自动部署（合进 master、在 `production` 环境批准）。部署只换 jar、不构建镜像：**镜像名称变了的版本，部署之前要先在服务器上用新版本的 `prepare-sandbox-images.sh` 准备好镜像**，新旧镜像可以并存。

运行账户 `oj-sandbox` 只加入 `docker` 组，应用目录 `/opt/oj-code-sandbox`，环境文件在 `/etc/oj-code-sandbox/`，日志在 `/var/log/oj-code-sandbox/`。安装参数、更新回滚和安全说明见 [服务端部署手册](./docs/server-deployment.md)。

## 项目结构

```
src/main/java/com/hjl/ojcodesandbox/
├── controller/          # HTTP 接口层（/health、/executeCode）
├── CodeSandbox.java     # 沙箱契约（根包）
├── auth/                # ECDSA 请求签名验签过滤器
├── sandbox/
│   ├── dispatch/        # 分发器 + 语言注册表（CodeSandboxRegistry）
│   ├── docker/          # Docker 执行引擎、命令结果、限量输出流
│   ├── language/        # 各语言沙箱实现（Java/C++/Go/Python/JS）
│   └── result/          # 结果模型、错误分类、诊断清洗、响应工厂
├── model/               # 请求/响应/枚举（ExecuteCodeRequest 等）
└── OjCodeSandboxApplication.java
deploy/
├── docker/              # 五种语言镜像的构建目录（各带判题读写库；java 含 AOT 训练程序，go 含缓存预热程序）
├── package-oj-sandbox.sh       # 生成离线部署包
├── prepare-sandbox-images.sh   # 准备五种语言镜像（开发机和服务器通用）
└── install-oj-sandbox.sh       # 服务器安装脚本（打包后为 install.sh）
```

## 相关仓库

| 仓库 | 说明 |
|---|---|
| [my-oj-backend](https://github.com/Huangjl-cn/my-oj-backend) | 后端：题目、判题调度、AI 陪练；接口契约和服务器部署脚本也在这里 |
| [my-oj-frontend](https://github.com/Huangjl-cn/my-oj-frontend) | 前端：Vue 3 + Monaco |

## 更多文档

- [服务端部署手册](./docs/server-deployment.md)
- [沙箱 Docker 镜像](./docs/sandbox-images.md)（镜像里有什么、C++ 读写库怎么加类型、固定版本、更新时要同步修改的位置）
- [错误诊断清洗逻辑](./docs/diagnostic-sanitizer-logic.md)
- [oj-runner：用例的执行和计量](./docs/oj-runner.md)
- [开发约定](./AGENTS.md)

## License

[MIT](./LICENSE)
