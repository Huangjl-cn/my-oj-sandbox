# 沙箱 Docker 镜像

五种语言各用一个镜像，都在官方镜像上加了判题读写库等东西，Dockerfile 在 `deploy/docker/<目录>/` 下，本地构建，不在 Docker Hub 上。基础镜像固定完整版本和多架构清单 digest（写在 Dockerfile 的 `FROM` 里，于 2026-08-10 通过 `docker buildx imagetools inspect` 核对），避免同一标签在不同时间指向不同内容。

| 语言 | 代码使用的镜像名称 | 构建目录 | 基础镜像 | 镜像里加的东西 |
| --- | --- | --- | --- | --- |
| C++ | `oj-code-sandbox/cpp:gcc15-r2` | `cpp` | `gcc:15.3.0-trixie` | 判题读写库（`/opt/oj`）、`bits/stdc++.h` 的预编译头、nlohmann/json `3.12.0` |
| Java | `oj-code-sandbox/java:temurin25-r2` | `java` | `eclipse-temurin:25.0.3_9-jdk-alpine-3.23` | Gson `2.14.0` 和判题读写库（`/opt/libs`）、JVM 和 javac 的 AOT 缓存（`/opt/oj`） |
| Python | `oj-code-sandbox/python:3.14-r2` | `python` | `python:3.14.6-alpine3.24` | 判题读写库 `oj`（`site-packages`），标准库和它预先编译成 `.pyc` |
| Go | `oj-code-sandbox/go:1.25-r1` | `go` | `golang:1.25.12-alpine3.24` | 判题读写库 `oj`（`$GOROOT/src/oj`）；编译缓存放在 `oj-gocache` 卷里，部署时预热 |
| JavaScript | `oj-code-sandbox/node:24-r1` | `javascript` | `node:24.19.0-alpine3.24` | 判题读写库 `oj`（`/node_modules/oj`） |

## 判题读写库：链表和二叉树

用例里链表写成数组 `[1,2,3]`，二叉树和 LeetCode 一样按层序写成数组、空位写 `null`：`[1,null,2,3]`，空的都是 `[]`。五种语言的读写库都有和 LeetCode 一样的 `ListNode`（`val`、`next`）和 `TreeNode`（`val`、`left`、`right`），负责和数组互相转换；写树时省略末尾的 `null`，答案是空指针时写 `[]`；链表或树里有环时（超过一百万个节点）报运行错误，不会一直输出到超时。

| 语言 | 引入 | 读一行 | 写答案 |
| --- | --- | --- | --- |
| C++ | `#include <oj/tree.hpp>`（链表 `oj/list.hpp`） | `TreeNode* root = oj::read<TreeNode*>();` | `oj::write(answer);` |
| Java | `import oj.io.*;`，`Gson JSON = Json.gson()` | `JSON.fromJson(line, TreeNode.class)` | `JSON.toJson(answer, TreeNode.class)` |
| Python | `from oj import TreeNode` | `TreeNode.from_list(json.loads(input()))` | `json.dumps(TreeNode.to_list(answer), separators=(",", ":"))` |
| JavaScript | `const { TreeNode } = require("oj");` | `TreeNode.fromArray(JSON.parse(line))` | `JSON.stringify(TreeNode.toArray(answer))` |
| Go | `import "oj"`，`type TreeNode = oj.TreeNode` | `oj.UnmarshalTree(line, &root)` | `oj.MarshalTree(answer)` |

链表把上面的 `TreeNode` 换成 `ListNode`、`Tree` 换成 `List`。Java 的 `Json.gson()` 和 `new Gson()` 的输出格式一样，只是多认得这两种类型，数组 `TreeNode[]` 等也能直接读写。

加新的数据结构（例如 N 叉树、图）：五个构建目录的读写库各加一份，镜像标签的 `r` 号加一，集成测试补上来回读写；后端加值类型和模板（见 my-oj-backend 的 `QuestionStarterCodeDefaults`）。

## 准备镜像

```bash
bash deploy/prepare-sandbox-images.sh   # 开发机需要能访问 Docker；服务器上用 sudo 执行部署包里的同名脚本
```

脚本先检查五个镜像，缺哪个就按 `deploy/docker/<目录>/Dockerfile` 构建哪个，一个一个来。已经都有时跳过构建。最后每次都预热 Go 的编译缓存：用 `deploy/docker/go/warm.go` 把做题常用的标准库包编译进 `oj-gocache` 卷，缓存是热的时候几秒就完。

构建需要能访问 Docker Hub、GitHub（nlohmann/json）和 Maven Central（Gson）；镜像准备好以后，沙箱处理请求时不联网。

服务器内存小时，构建 C++ 镜像的预编译头那一步会因为换页慢很多（实测前后端都开着时要两分多钟，期间网站会变慢），挑访问少的时候；以后只改读写库的头文件时这一层用缓存，不会重编。

## C++：判题读写库

初始代码模板用 `oj::read<类型>()` 读一行输入、`oj::write(答案)` 打印答案，格式和 nlohmann/json 完全一样（紧凑、对象的键按字典序）：

```cpp
#include <oj/io.hpp>

int main() {
    std::vector<int> nums = oj::read<std::vector<int>>();
    int target = oj::read<int>();
    std::vector<int> answer;
    oj::write(answer);
}
```

nlohmann/json 整个写在头文件里，用户代码每 include 一次就要把它编译一遍（实测两数之和 8.4 秒、266MB）。读写库把它拆成两层：

| 文件 | 内容 |
| --- | --- |
| `deploy/docker/cpp/oj/io.cpp` → `/opt/oj/lib/liboj.a` | JSON 的解析和生成，用 nlohmann/json 实现，构建镜像时编译一次 |
| `oj/include/oj/core.hpp` | 上面这层的接口：`Value`（读到的 JSON 值）、`Out`（要写的 JSON 值）。覆盖 JSON 的全部取值，以后不用改 |
| `oj/include/oj/io.hpp` | C++ 类型和 JSON 的对应关系（`Codec<T>`），用户代码 include 它 |
| `oj/include/oj/list.hpp`、`tree.hpp` | 链表 `ListNode*`、二叉树 `TreeNode*`（见上面「链表和二叉树」） |

支持的类型：`int`、`long`、`long long`、`float`、`double`、`bool`、`char`（长度为 1 的字符串）、`std::string`，以及由它们组合出来的 `std::vector<T>`（任意层）、`std::optional<T>`（`null`）、`std::map<std::string, T>` 和 `std::unordered_map<std::string, T>`（对象）。不支持的类型在编译时报 `oj::read / oj::write does not support this type`。

加新类型：

- 已有类型组合出来的（长整数数组、字符串矩阵、三维数组、可空整数数组……）：什么都不用改。
- 新的结构（例如 N 叉树、图）：在 `oj/include/oj/` 下新加一个头文件，写一个 `Codec` 特化，参照 `tree.hpp`。`core.hpp` 和 `io.cpp` 不用动；镜像标签的 `r` 号加一（见下面的更新规则），重新构建时编库和预编译头的层直接用缓存，只多拷一层头文件。

编译命令（`DockerCppCodeSandbox`）：

- `-include bits/stdc++.h`，预编译头在 `/opt/oj/pch`：所有代码先带上预编译好的标准库，用户自己怎么写 include 都不用再解析它（不写 include 也能用标准库，和 LeetCode 一样）。预编译头只在编译参数一致时才会被用上，Dockerfile 的 `CXXFLAGS` 要和编译命令里的一致（`LanguageDefinitionsTest` 检查），用不上时不报错，只是变慢。预编译头有 111MB，编译时它和编译器（一共约 120～160MB）都要留在内存里（文件缓存）；整机内存紧、放不下时会被挤掉又读回来，反复读盘，编译从 1 秒多变成 30 秒超时（2026-12 在 1.6GB 的机器上遇到过，升到 4GB 后恢复）。
- `--param ggc-min-expand=10 --param ggc-min-heapsize=32768`：让 GCC 勤回收内存，编译重的代码时内存峰值低得多（直接 include nlohmann/json 的代码从 266MB 降到 146MB），正常代码几乎不受影响。
- `-loj`：链接读写库，没用到时不会带进来。

以前的代码直接 include `nlohmann/json.hpp` 也照常能编译，只是慢；这样的代码编译时占满全部编译名额，单独编译（`CompileSlots`）。

## Java：AOT 缓存

JDK 25 的 AOT 缓存把类的加载、链接结果存下来，下次启动直接用。构建镜像时，训练程序（`deploy/docker/java/aot/oj/aot/Train.java`，打成 `/opt/oj/oj-aot.jar`）按初始代码模板的方式读写一遍、用一遍常用集合，生成 `/opt/oj/app.aot`；再用 javac 编译一次，生成 `/opt/oj/javac.aot`。

- 运行时的类路径必须以生成时的类路径（`/opt/libs/gson.jar:/opt/oj/oj-aot.jar`）开头，用户代码的 `/app` 放在后面；GC 两边都指定 `-XX:+UseSerialGC`。对不上时 JVM 不用缓存，照常运行，只是慢一些（`LanguageDefinitionsTest` 检查参数，集成测试用 `-XX:AOTMode=on` 确认真的用上了）。
- 训练程序放在 `oj.aot` 包里，不会和用户代码里的类重名。
- 运行用户程序时保留 C2 编译器（只用 C1 时计算多的程序慢好几倍）；javac 只用 C1。
- 缓存和镜像里的 JDK、Gson 绑定，升级时重新构建镜像就会重新生成。

## Python：预编译的标准库

官方镜像不带标准库的 `.pyc`，容器的根文件系统又是只读的，每次运行都要重新编译用到的模块。镜像构建时用 `compileall` 编好。容器环境里不能设置 `PYTHONPYCACHEPREFIX`：设了以后 Python 只去那个目录找 `.pyc`，镜像里的就用不上了。只有检查语法的命令单独设它（`env PYTHONPYCACHEPREFIX=/tmp/python-cache python -m py_compile main.py`）：否则 `main.py` 的 `.pyc` 会以 root 身份写进工作目录的 `__pycache__`，沙箱服务的账号删不掉，每次请求都留下一个工作目录。

## Go：编译缓存

编译容器挂载 `oj-gocache` 卷作为 `GOCACHE`，标准库的构建产物跨提交复用；缓存丢了以后第一次编译要从头编标准库（约 19 秒、218MB），所以部署时预热。编译时加 `-ldflags=-s -w`，不写符号表和调试信息，链接快一些，出错时的堆栈仍然带函数名和行号。

## 手动构建

```bash
for language in cpp java python go javascript; do
    docker build --tag "oj-code-sandbox/<名称:标签，见上表>" "deploy/docker/${language}"
done
```

每个镜像的名称和标签以 `deploy/prepare-sandbox-images.sh` 为准。验证：`RUN_DOCKER_TESTS=true mvn test -Dtest=DockerSandboxIntegrationTest`。

## 更新规则

完整标签仍可能被上游重新发布，digest 才是最终约束，不要把一个版本标签和另一个版本的 digest 混用。

**`deploy/docker/<目录>/` 下的任何内容变了（Dockerfile、读写库、训练程序），都要把镜像标签的 `r` 号加一**（例如 `cpp:gcc15-r1` → `cpp:gcc15-r2`）。准备脚本按镜像名判断要不要构建，名字不变就不会重新构建。

镜像名称写在这几处，要一起改：

- `src/main/java/.../sandbox/language/Docker*CodeSandbox.java` 的 `IMAGE`（集成测试也引用它）
- `deploy/prepare-sandbox-images.sh`（镜像名称）
- `deploy/install-oj-sandbox.sh`（安装后检查的镜像名称）
- `deploy/docker/*/Dockerfile`（基础镜像和依赖版本）
- 本文和 README 的镜像表
- my-oj-backend 的 `QuestionSubmitLanguageEnum`（前端展示的语言版本，如 Java 25、Go 1.25）

`LanguageDefinitionsTest` 会检查前三处的镜像名称一致。改了 `oj/io.hpp` 的用法时，同步 my-oj-backend 的 C++ 初始代码模板（`QuestionStarterCodeDefaults`）。

服务器上的部署（`deploy.sh sandbox`）只换 jar，不构建镜像：镜像名称变了的版本，部署之前先在服务器上用新版本的 `prepare-sandbox-images.sh` 准备好镜像，见 [服务器部署](server-deployment.md#更新和回滚)。

参考资料：

- [Docker 构建最佳实践：固定基础镜像](https://docs.docker.com/build/building/best-practices/#pin-base-image-versions)
- [Docker 镜像 digest](https://docs.docker.com/dhi/core-concepts/digests/)
- [JEP 483: Ahead-of-Time Class Loading & Linking](https://openjdk.org/jeps/483)、[JEP 514: Ahead-of-Time Command-Line Ergonomics](https://openjdk.org/jeps/514)
- [GCC 预编译头](https://gcc.gnu.org/onlinedocs/gcc/Precompiled-Headers.html)
