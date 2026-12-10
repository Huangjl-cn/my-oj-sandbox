# oj-runner：运行容器里的执行和计量

代码在 `runner/oj-runner.c`，引擎侧在 `DockerExecutionEngine` 和 `sandbox/runner/`。

## 做法

每次请求两个容器：编译容器照旧；运行容器只启动一次，用一次 `docker exec`（root 身份）启动 runner，由它依次跑完所有用例，一个没通过就停下。

runner 对每个用例：

1. 读 `.cases/<i>.in`（标准输入）和 `.cases/<i>.args`（追加参数，旧接口用），fork 出子进程；
2. 子进程：`setsid` 自成进程组；标准输入接到用例文件，标准输出、标准错误接到管道；`oom_score_adj = 1000`（内存不够先杀它；运行容器是 -1000，runner 和 1 号进程不会被杀，调高不需要特权）；设 `RLIMIT_CPU`（兜底）、`RLIMIT_FSIZE`、`RLIMIT_CORE`、`RLIMIT_STACK`（256MB，C++ 深递归不会因为 8MB 默认栈崩）；降到 nobody（65534），`PR_SET_NO_NEW_PRIVS`；然后 exec；
3. 父进程每 10ms 轮询：读管道（标准输出超过 1MB 判输出超限并杀掉，标准错误只留前 64KB）；从 `/proc/<pid>/stat` 读 CPU 时间，超过上限就杀；墙钟超过上限（CPU 上限 ×2 + 1 秒）也杀，兜住只睡眠的程序；
4. 用 `wait4` 取这个子进程的 `rusage`：**时间 = utime + stime**，**内存 = ru_maxrss**；
5. 判结论：被 SIGKILL 结束时先等容器的内存用量降下来（用户程序被 OOM 杀掉以后内存过一会儿才还回来，这期间 runner 自己申请内存会失败），最多 1 秒；被掐断或 CPU 超限 → TLE；容器 cgroup 的 `memory.events` 里 `oom_kill` 变多 → MLE（读不到计数时，没人发的 SIGKILL 也判 MLE）；被信号杀掉或退出码非 0 → RE；exec 失败 → SE；
6. 清理：杀掉进程组；在容器里再 `kill(-1, SIGKILL)` 杀掉除 1 号进程和自己以外的全部（防 `setsid` 逃出进程组的后台进程）。runner 自己是 subreaper，孤儿进程挂到它名下，所以能全部收尸，不会留下僵尸占进程数；以 nobody 身份清空 `/tmp`。

每个用例往标准输出写一行 JSON（输出用 base64）。用户程序的标准输出是另一根管道，拿不到这个通道，伪造不了结果；它以 nobody 运行，也杀不掉、调试不了 root 身份的 runner（runner 还设了 `PR_SET_DUMPABLE = 0`）。

运行容器去掉全部能力，只留 runner 要用的 `SETUID`、`SETGID`（降权）和 `KILL`（清理 nobody 的进程）。工作目录对 nobody 只读。

## 取舍

- **为什么不直接往 `docker exec` 灌标准输入**：要靠 docker-java 劫持连接写数据，什么时候关输入、程序读不到 EOF 一直等这类问题很难查。写成文件再接到标准输入，EOF 和字节都是确定的。
- **为什么不把所有用例放进一个输入、程序只跑一次**：JVM 只启动一次会更快，但每个用例的时间、内存分不开，一个用例崩了其他都没结果，用户代码还得自己写循环。
- **为什么用 `ru_maxrss` 而不是 cgroup 峰值**：容器的 cgroup 峰值含页缓存和容器里的其他进程，而且内核 6.12 之前 `memory.peak` 不能清零，按用例统计就得每个用例重启容器。`ru_maxrss` 是单个进程的常驻内存峰值，不含页缓存，数字稳定；多进程程序只算最大的那个（OJ 程序基本是单进程，总量仍受运行容器的内存上限限制，即请求的 `memoryLimit`）。
- **CPU 时间的精度**：`rusage` 是微秒级；掐断超时的程序按 10ms 轮询，超出上限的部分最多十几毫秒。

## 实测（CI，ubuntu-latest，运行容器 1 核）

| 语言 | 空程序 CPU 时间 | 空程序内存 |
|---|---|---|
| Java（JDK 25） | 31 ms | 37 MB |
| C++ | 1 ms | 3.6 MB |
| Go | 1 ms | 1.9 MB |
| Python | 20 ms | 8.9 MB |
| JavaScript（Node 24） | 33 ms | 49.6 MB |

同一段 C++ 循环提交三次：98 / 91 / 92 ms。

## 下一步

隔离仍然靠 Docker，每次请求还要建两个容器（约 1 秒）。之后可以把隔离换成自己写的：每次运行用 `clone` 建新的命名空间，挂只读根文件系统、`pivot_root`，每次运行一个 cgroup v2（`cpu.stat`、`memory.peak`、`cgroup.kill`），加 seccomp。runner 的执行和计量逻辑可以照用。
