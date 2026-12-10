# 代码沙箱服务器部署

代码沙箱以宿主机 Java 进程运行，通过 `/var/run/docker.sock` 调用本机 Docker Engine。用户代码仍然只在受限容器中编译和执行。

## 业务目录

服务器上的 `my-oj` 目录由 my-oj-backend 仓库的 `deploy/` 目录（compose、后端、前端）加上本仓库生成的 `oj-sandbox` 部署包组成：

```text
my-oj/
├── oj-backend/
├── oj-frontend/
├── oj-sandbox/
│   ├── oj-code-sandbox-<version>.jar
│   ├── install.sh
│   ├── prepare-sandbox-images.sh
│   ├── SHA256SUMS
│   ├── docker/              # 五种语言镜像的构建目录（Dockerfile、判题读写库、Java 训练程序、Go 缓存预热程序）
│   │   ├── cpp/
│   │   ├── java/
│   │   ├── python/
│   │   ├── go/
│   │   └── javascript/
│   ├── runner/
│   │   └── oj-runner
│   └── runtime/
│       └── java8/
└── docker-compose.yml
```

`oj-sandbox` 是完整的离线部署包，不需要 Makefile。Java 8、JAR、安装脚本和校验清单作为一个版本交付，服务器安装过程不访问 Maven Central、GitHub 或 Adoptium。

运行时使用以下系统目录：

```text
/opt/oj-code-sandbox/releases/      已安装的不可变版本
/opt/oj-code-sandbox/current        当前版本软链接
/etc/oj-code-sandbox/               服务环境变量
/etc/systemd/system/                systemd unit
/var/lib/oj-code-sandbox/tmpCode/   用户代码临时目录
/var/log/oj-code-sandbox/           应用滚动日志
```

## 本地制作离线包

打包机必须是 Linux x86_64（Windows 上用 WSL2），需要 Maven、JDK 8（不能用 JDK 21 及以上，Lombok 1.18.28 不支持）、`curl`、`tar`、`sha256sum`，并能访问 GitHub 下载 JRE。在项目根目录执行：

```bash
bash deploy/package-oj-sandbox.sh
```

脚本执行 `mvn clean package`，下载并校验 Eclipse Temurin `8u502-b07` x64 JRE，然后生成部署目录：

```text
deploy/oj-sandbox/
```

`deploy/oj-sandbox` 是本地生成的部署产物，不提交到 Git。把它整个上传到服务器的 `my-oj/` 下，例如：

```bash
scp -r deploy/oj-sandbox <用户>@<服务器>:/absolute/path/my-oj/
```

部署包里的 `install.sh` 由 `deploy/install-oj-sandbox.sh` 复制而来，`prepare-sandbox-images.sh` 和整个 `docker/` 目录也一并打包，都在服务器上执行。

Temurin 发行文件固定为：

```text
OpenJDK8U-jre_x64_linux_hotspot_8u502b07.tar.gz
SHA-256: f1a7bea0804bfa5627dac412fe7a0d751c4228592e356d6a32a30da54a48ed7a
```

如果本地已经保存该发行包，可以避免再次下载：

```bash
TEMURIN_JRE_ARCHIVE=/absolute/path/OpenJDK8U-jre_x64_linux_hotspot_8u502b07.tar.gz \
  bash deploy/package-oj-sandbox.sh
```

## 服务器安装

要求服务器为 `Linux x86_64`、使用 systemd，并已安装 Docker Engine。确认部署目录位于 `my-oj/oj-sandbox` 后执行：

```bash
cd /absolute/path/my-oj
sudo bash oj-sandbox/prepare-sandbox-images.sh   # 准备五种语言的镜像，已存在时直接跳过
sudo bash oj-sandbox/install.sh                  # 安装并启动服务
```

`prepare-sandbox-images.sh` 会先检查五个目标镜像，已存在的不重复构建或下载；缺失的用随部署目录提供的 Dockerfile 一个一个构建。最后预热 Go 的编译缓存。处理缺失镜像需要服务器能访问 Docker Hub、GitHub 和 Maven Central；镜像准备完成后，沙箱处理用户请求时不会联网下载依赖。

在内存小的服务器上构建 C++ 镜像时，编译读写库和预编译头各要十几秒、两百 MB 左右内存（已经用参数压低过），尽量挑访问少的时候。

镜像里有什么、固定的版本和 digest、手动命令见 [沙箱 Docker 镜像](sandbox-images.md)。

`install.sh` 会启动服务并设置开机自启。安装完成后检查：

```bash
sudo systemctl status oj-code-sandbox --no-pager
curl http://127.0.0.1:8100/health
```

安装脚本依次：

1. 使用 `SHA256SUMS` 校验 JAR、Java 8、oj-runner 和安装脚本，并确认包内 Java 是固定的 Temurin 版本。
2. 启用 Docker 服务。
3. 创建专用的 `oj-sandbox` 系统账号并加入 Docker 组，创建工作目录、日志目录和配置目录。
4. 将当前包（JAR、Java 8、`runner/oj-runner`）复制为 `/opt/oj-code-sandbox/releases` 下的不可变版本，原子切换 `/opt/oj-code-sandbox/current` 软链接。oj-runner 属主 root、所有人可执行：它只读挂进运行容器，在容器里以 root 身份运行。
5. 写入服务专用的环境文件（`JAVA_HOME`、`PATH`、Docker 地址、Spring profile、`CODESANDBOX_RUNNER_PATH` 等）和 systemd unit。
6. 确认服务账号能读写 Docker socket，检查五种语言所需的镜像并提示缺失项。
7. 停止旧服务、启动新服务，等待 `/health` 通过。

Java 环境变量只对 `oj-code-sandbox.service` 生效，不修改服务器默认 Java，也不影响 OJ 后端。

## 安装参数

默认监听 `0.0.0.0:8100`，JVM 堆 `64m` 到 `192m`（SerialGC，元空间最多 128m，堆用光直接退出、由 systemd 重启），`MALLOC_ARENA_MAX=2`，整个服务的内存上限（systemd `MemoryMax`）384M。沙箱、MySQL、后端和用户代码容器在同一台 1.6GB 内存的机器上，这些上限按后端仓库的内存预算定（见 my-oj-backend 的 AGENTS.md「部署」）。可以在安装时覆盖：

```bash
sudo \
  SERVER_ADDRESS=0.0.0.0 \
  SERVER_PORT=8100 \
  JAVA_XMS=64m \
  JAVA_XMX=192m \
  MEMORY_MAX=384M \
  bash oj-sandbox/install.sh
```

环境文件（`/etc/oj-code-sandbox/oj-code-sandbox.env`）和 systemd 单元只在运行安装脚本时写，自动部署只换版本目录、重启服务；改了这些参数要重新运行安装脚本。

通过安全组或防火墙限制只有 OJ 后端能够访问 `8100` 端口。

## 服务管理

```bash
sudo systemctl status oj-code-sandbox
sudo systemctl restart oj-code-sandbox
sudo systemctl stop oj-code-sandbox
sudo journalctl -u oj-code-sandbox -f
```

生产 profile 同时将滚动日志写入 `/var/log/oj-code-sandbox`，并且启动时删掉上次异常退出时没删掉的编译、运行容器（按 `oj-code-sandbox` 标签认，只删本服务建的；配置项 `codesandbox.remove-leftover-containers`）。

## 更新和回滚

第一次安装用上面的 `install.sh`，之后的更新走自动部署：

- 合进 master 后，GitHub Actions（`.github/workflows/deploy.yml`）打离线部署包；在 `production` 环境批准后，通过 SSH 交给服务器上的 `deploy.sh sandbox <提交号>`（脚本在 my-oj-backend 仓库的 `deploy/server/`，和前后端共用部署账号和钥匙）。
- `deploy.sh` 校验 `SHA256SUMS`，把 jar、Java 8 和 oj-runner 放进 `/opt/oj-code-sandbox/releases/<时间-提交号>`，切换 `current`，重启服务，等 `/health`；不通过就切回上一版。保留最近 5 个版本。
- 开通前要在服务器上运行一次 `sudo bash setup-server.sh --sandbox`（同在 my-oj-backend 仓库）：让部署账号能写 `releases/`、切换 `current`，并且只能用 sudo 执行 `systemctl restart oj-code-sandbox` 这一条命令；再给沙箱仓库生成一把自己的部署钥匙，服务器上限定它只能部署、回滚沙箱（`deploy.sh --only sandbox`）。
- 沙箱仓库的 Settings → Environments 里建 `production` 环境，填上 `setup-server.sh --sandbox` 打印的 `DEPLOY_HOST`、`DEPLOY_PORT`、`DEPLOY_KNOWN_HOSTS`、`DEPLOY_SSH_KEY`。
- 手动重新执行 `install.sh` 会把 `/opt/oj-code-sandbox` 的权限改回只有 root 能写，之后要再运行一次 `setup-server.sh --sandbox`。
- **镜像名称变了的版本**（升级语言版本，或改了 `deploy/docker/` 下的内容），`deploy.sh` 只换 jar、不构建镜像，所以要在批准部署之前，先在服务器上用新版本的 `deploy/` 目录（或 CI 产出的部署包）执行一次 `sudo bash prepare-sandbox-images.sh`。新旧镜像名称不同，可以并存，旧版本沙箱照常运行；新版本部署通过后，旧镜像可以删掉（`docker image rm <旧镜像>`）。

回滚：在服务器上执行 `sudo -u deploy /opt/my-oj-deploy/deploy.sh rollback sandbox`，或者手动把 `current` 指回旧版本再重启：

```bash
sudo ln -sfn /opt/oj-code-sandbox/releases/<旧版本> /opt/oj-code-sandbox/current
sudo systemctl restart oj-code-sandbox
```

## 安全说明

加入 Docker 组等价于授予服务账号较高的宿主机权限，因此该账号不能用于其他业务，也不能通过未加密的 TCP 端口暴露 Docker daemon。

接口用 ECDSA 请求签名鉴权，沙箱只持有生产公钥（`application-prod.yml`），不持有秘密；轮换密钥需要重新打包部署，步骤见 my-oj-backend 的 `docs/sandbox-auth/README.md`。

沙箱限制同时编译的份数（最多 2 份，直接 include nlohmann/json 的 C++ 代码单独编译，见 `CompileSlots`）、同时处理的执行请求数（4 个，多出来的返回 503，见 `ExecutionLimitFilter`）和请求体大小（40MB）；验签前只查请求头，请求体读进内存后才验签，而 key-id 是公开的，所以端口只应该让后端访问（安全组、防火墙或监听地址），不要对公网开放。每个请求的运行容器最多 256MB 内存。
