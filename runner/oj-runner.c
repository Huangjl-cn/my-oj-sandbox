/*
 * oj-runner：在运行容器里依次执行每个用例，测量时间和内存。
 *
 * 由沙箱用一次 docker exec（root 身份）启动，容器不重启。每个用例：
 *   1. fork 出子进程，标准输入接到 <case-dir>/<i>.in，标准输出、标准错误接到管道；
 *   2. 子进程设资源上限，降为低权限用户，禁止再提权，然后 exec 用户程序；
 *   3. 父进程读管道、按 CPU 时间和墙钟时间计时，超限就杀；结束后用 wait4 取 CPU 时间和内存峰值；
 *   4. 杀掉这个用例留下的所有进程，清空临时目录，再跑下一个。
 * 每个用例往标准输出写一行 JSON，输出内容用 base64，用户程序拿不到这个通道，不能伪造结果。
 * 一个用例没通过就停下，不再跑后面的。
 *
 * 用法：oj-runner [选项] -- 程序 [参数...]
 *   --case-dir DIR            用例文件所在目录：<i>.in 是标准输入，<i>.args 是追加参数（以 \0 分隔，可省略）
 *   --cases N                 用例个数，编号 0..N-1
 *   --cpu-ms MS               每个用例的 CPU 时间上限
 *   --wall-ms MS              每个用例的墙钟时间上限（防睡眠、死等）
 *   --output-limit BYTES      每个用例的标准输出上限
 *   --total-output-limit B    所有用例标准输出加起来的上限
 *   --stderr-limit BYTES      标准错误只保留前这么多字节
 *   --stack-kb KB             子进程的栈上限
 *   --uid UID --gid GID       以 root 运行时，用户程序降到这个身份
 *   --clean DIR               每个用例结束后清空这个目录（以降权后的身份删）
 *   --kill-all                每个用例结束后杀掉容器里除 1 号进程和自己以外的所有进程（只在容器里生效）
 *
 * 输出（每个用例一行）：
 *   {"case":0,"status":"OK","exitCode":0,"signal":0,"cpuMs":12,"wallMs":15,"memoryKb":3800,
 *    "stdout":"<base64>","stderr":"<base64>"}
 *   status：OK 正常退出码 0；RE 非零退出或被信号终止；TLE 超时；MLE 内存超限（被 OOM 杀掉）；
 *           OLE 输出超限；SE 程序没能启动（stderr 里是原因）。
 * 参数错误等自身问题写到标准错误并以 2 退出。
 */
#define _GNU_SOURCE
#include <dirent.h>
#include <errno.h>
#include <fcntl.h>
#include <ftw.h>
#include <grp.h>
#include <limits.h>
#include <poll.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/prctl.h>
#include <sys/resource.h>
#include <sys/stat.h>
#include <sys/syscall.h>
#include <sys/types.h>
#include <sys/wait.h>
#include <time.h>
#include <unistd.h>

#define POLL_INTERVAL_MS 10
/* 用户程序退出后，再等它留下的进程关掉管道的最长时间 */
#define DRAIN_GRACE_MS 200
#define READ_CHUNK 65536

struct options {
    const char *case_dir;
    int cases;
    long cpu_ms;
    long wall_ms;
    size_t output_limit;
    size_t total_output_limit;
    size_t stderr_limit;
    long stack_kb;
    int drop_privileges;
    uid_t uid;
    gid_t gid;
    const char *clean_dir;
    int kill_all;
    char **command;
    int command_count;
};

struct buffer {
    char *data;
    size_t length;
    size_t capacity;
    size_t limit;
    int overflowed;
};

enum kill_reason { KILL_NONE, KILL_CPU, KILL_WALL, KILL_OUTPUT };

static void die(const char *message) {
    fprintf(stderr, "oj-runner: %s: %s\n", message, strerror(errno));
    exit(2);
}

static void usage(const char *message) {
    fprintf(stderr, "oj-runner: %s\n", message);
    exit(2);
}

static long monotonic_ms(void) {
    struct timespec now;
    clock_gettime(CLOCK_MONOTONIC, &now);
    return (long) now.tv_sec * 1000L + now.tv_nsec / 1000000L;
}

static long parse_long(const char *text, const char *name) {
    char *end = NULL;
    errno = 0;
    long value = strtol(text, &end, 10);
    if (errno != 0 || end == text || *end != '\0' || value < 0) {
        fprintf(stderr, "oj-runner: invalid %s: %s\n", name, text);
        exit(2);
    }
    return value;
}

static void parse_options(int argc, char **argv, struct options *options) {
    memset(options, 0, sizeof(*options));
    options->cpu_ms = 1000;
    options->wall_ms = 3000;
    options->output_limit = 1024 * 1024;
    options->total_output_limit = 16 * 1024 * 1024;
    options->stderr_limit = 64 * 1024;
    options->stack_kb = 256 * 1024;
    int index = 1;
    for (; index < argc; index++) {
        const char *name = argv[index];
        if (strcmp(name, "--") == 0) {
            index++;
            break;
        }
        if (strcmp(name, "--kill-all") == 0) {
            options->kill_all = 1;
            continue;
        }
        if (index + 1 >= argc) {
            usage("option needs a value");
        }
        const char *value = argv[++index];
        if (strcmp(name, "--case-dir") == 0) {
            options->case_dir = value;
        } else if (strcmp(name, "--cases") == 0) {
            options->cases = (int) parse_long(value, name);
        } else if (strcmp(name, "--cpu-ms") == 0) {
            options->cpu_ms = parse_long(value, name);
        } else if (strcmp(name, "--wall-ms") == 0) {
            options->wall_ms = parse_long(value, name);
        } else if (strcmp(name, "--output-limit") == 0) {
            options->output_limit = (size_t) parse_long(value, name);
        } else if (strcmp(name, "--total-output-limit") == 0) {
            options->total_output_limit = (size_t) parse_long(value, name);
        } else if (strcmp(name, "--stderr-limit") == 0) {
            options->stderr_limit = (size_t) parse_long(value, name);
        } else if (strcmp(name, "--stack-kb") == 0) {
            options->stack_kb = parse_long(value, name);
        } else if (strcmp(name, "--uid") == 0) {
            options->uid = (uid_t) parse_long(value, name);
            options->drop_privileges = 1;
        } else if (strcmp(name, "--gid") == 0) {
            options->gid = (gid_t) parse_long(value, name);
        } else if (strcmp(name, "--clean") == 0) {
            options->clean_dir = value;
        } else {
            fprintf(stderr, "oj-runner: unknown option %s\n", name);
            exit(2);
        }
    }
    if (options->case_dir == NULL) {
        usage("--case-dir is required");
    }
    if (index >= argc) {
        usage("program to run is required after --");
    }
    options->command = argv + index;
    options->command_count = argc - index;
}

static void buffer_init(struct buffer *buffer, size_t limit) {
    buffer->data = NULL;
    buffer->length = 0;
    buffer->capacity = 0;
    buffer->limit = limit;
    buffer->overflowed = 0;
}

/* 追加到上限为止，超出的部分丢掉并记下 overflowed */
static void buffer_append(struct buffer *buffer, const char *source, size_t count) {
    size_t room = buffer->limit > buffer->length ? buffer->limit - buffer->length : 0;
    size_t take = count < room ? count : room;
    if (take < count) {
        buffer->overflowed = 1;
    }
    if (take == 0) {
        return;
    }
    if (buffer->length + take > buffer->capacity) {
        size_t capacity = buffer->capacity == 0 ? 4096 : buffer->capacity;
        while (capacity < buffer->length + take) {
            capacity *= 2;
        }
        char *data = realloc(buffer->data, capacity);
        if (data == NULL) {
            die("realloc");
        }
        buffer->data = data;
        buffer->capacity = capacity;
    }
    memcpy(buffer->data + buffer->length, source, take);
    buffer->length += take;
}

static void write_base64(const struct buffer *buffer) {
    static const char alphabet[] = "ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyz0123456789+/";
    const unsigned char *data = (const unsigned char *) buffer->data;
    size_t length = buffer->length;
    char out[4];
    for (size_t i = 0; i + 2 < length; i += 3) {
        out[0] = alphabet[data[i] >> 2];
        out[1] = alphabet[((data[i] & 0x03) << 4) | (data[i + 1] >> 4)];
        out[2] = alphabet[((data[i + 1] & 0x0f) << 2) | (data[i + 2] >> 6)];
        out[3] = alphabet[data[i + 2] & 0x3f];
        fwrite(out, 1, 4, stdout);
    }
    size_t rest = length % 3;
    if (rest > 0) {
        size_t i = length - rest;
        out[0] = alphabet[data[i] >> 2];
        if (rest == 1) {
            out[1] = alphabet[(data[i] & 0x03) << 4];
            out[2] = '=';
        } else {
            out[1] = alphabet[((data[i] & 0x03) << 4) | (data[i + 1] >> 4)];
            out[2] = alphabet[(data[i + 1] & 0x0f) << 2];
        }
        out[3] = '=';
        fwrite(out, 1, 4, stdout);
    }
}

/* 读整个文件；不存在时返回 NULL 且 *length 为 0 */
static char *read_file(const char *path, size_t *length) {
    *length = 0;
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        if (errno == ENOENT) {
            return NULL;
        }
        die(path);
    }
    struct buffer buffer;
    buffer_init(&buffer, SIZE_MAX);
    char chunk[READ_CHUNK];
    for (;;) {
        ssize_t count = read(fd, chunk, sizeof(chunk));
        if (count < 0) {
            if (errno == EINTR) {
                continue;
            }
            die(path);
        }
        if (count == 0) {
            break;
        }
        buffer_append(&buffer, chunk, (size_t) count);
    }
    close(fd);
    *length = buffer.length;
    return buffer.data;
}

/* 程序参数 = 基础命令 + <i>.args 里以 \0 分隔的追加参数 */
static char **build_argv(const struct options *options, const char *args_path, char **storage) {
    size_t length = 0;
    char *extra = read_file(args_path, &length);
    *storage = extra;
    size_t extra_count = 0;
    for (size_t i = 0; i < length; i++) {
        if (extra[i] == '\0') {
            extra_count++;
        }
    }
    char **argv = calloc((size_t) options->command_count + extra_count + 1, sizeof(char *));
    if (argv == NULL) {
        die("calloc");
    }
    size_t position = 0;
    for (int i = 0; i < options->command_count; i++) {
        argv[position++] = options->command[i];
    }
    size_t start = 0;
    for (size_t i = 0; i < length; i++) {
        if (extra[i] == '\0') {
            argv[position++] = extra + start;
            start = i + 1;
        }
    }
    argv[position] = NULL;
    return argv;
}

/* 容器 cgroup 里被 OOM 杀掉的次数；读不到返回 -1 */
static long read_oom_kills(void) {
    static const char *paths[] = {
            "/sys/fs/cgroup/memory.events",
            "/sys/fs/cgroup/memory/memory.oom_control",
    };
    for (size_t p = 0; p < sizeof(paths) / sizeof(paths[0]); p++) {
        FILE *file = fopen(paths[p], "re");
        if (file == NULL) {
            continue;
        }
        char line[256];
        long value = -1;
        while (fgets(line, sizeof(line), file) != NULL) {
            if (strncmp(line, "oom_kill ", 9) == 0) {
                value = strtol(line + 9, NULL, 10);
                break;
            }
        }
        fclose(file);
        if (value >= 0) {
            return value;
        }
    }
    return -1;
}

/* 读 cgroup 文件里的一个数：读到返回它；文件不存在或内容是 max（不限）返回 -2；暂时读不了（比如内存不够）返回 -1。
 * 用 open/read 读到栈上，不经过 malloc */
static long read_cgroup_number(const char *path) {
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        return errno == ENOENT ? -2 : -1;
    }
    char text[64];
    ssize_t length = read(fd, text, sizeof(text) - 1);
    close(fd);
    if (length <= 0) {
        return -1;
    }
    text[length] = '\0';
    if (strncmp(text, "max", 3) == 0) {
        return -2;
    }
    return strtol(text, NULL, 10);
}

/* 用户程序被内核因为内存不够杀掉以后，它占的内存要过一会儿才真正还给容器；这期间 runner 自己再申请内存
 * （打开文件、写管道、fork）也会碰到容器的上限，再触发一次 OOM。等容器的用量降到上限以下再接着做，最多等 1 秒。
 * 运行容器的 oom_score_adj 是 -1000，runner 和 1 号进程不会被杀，只是申请会失败，所以要等 */
static void wait_for_memory_release(void) {
    long deadline = monotonic_ms() + 1000;
    for (;;) {
        long max = read_cgroup_number("/sys/fs/cgroup/memory.max");
        if (max == -2) {
            return;
        }
        long current = max > 0 ? read_cgroup_number("/sys/fs/cgroup/memory.current") : -1;
        if (current == -2 || (current >= 0 && current + 8L * 1024 * 1024 <= max)) {
            return;
        }
        if (monotonic_ms() > deadline) {
            return;
        }
        struct timespec pause = {0, 2 * 1000000L};
        nanosleep(&pause, NULL);
    }
}

/* /proc/<pid>/stat 里的 utime + stime，换算成毫秒；读不到返回 -1 */
static long read_process_cpu_ms(pid_t pid) {
    char path[64];
    snprintf(path, sizeof(path), "/proc/%d/stat", (int) pid);
    int fd = open(path, O_RDONLY | O_CLOEXEC);
    if (fd < 0) {
        return -1;
    }
    char text[1024];
    ssize_t count = read(fd, text, sizeof(text) - 1);
    close(fd);
    if (count <= 0) {
        return -1;
    }
    text[count] = '\0';
    /* 进程名可能带空格和括号，从最后一个 ')' 往后数：state 是第 3 个字段，utime、stime 是第 14、15 个 */
    char *cursor = strrchr(text, ')');
    if (cursor == NULL) {
        return -1;
    }
    cursor++;
    unsigned long long utime = 0;
    unsigned long long stime = 0;
    int field = 2;
    char *save = NULL;
    for (char *token = strtok_r(cursor, " ", &save); token != NULL; token = strtok_r(NULL, " ", &save)) {
        field++;
        if (field == 14) {
            utime = strtoull(token, NULL, 10);
        } else if (field == 15) {
            stime = strtoull(token, NULL, 10);
            break;
        }
    }
    long ticks = sysconf(_SC_CLK_TCK);
    if (ticks <= 0) {
        ticks = 100;
    }
    return (long) ((utime + stime) * 1000ULL / (unsigned long long) ticks);
}

static void set_limit(int resource, rlim_t soft, rlim_t hard) {
    struct rlimit limit = {soft, hard};
    setrlimit(resource, &limit);
}

/* 子进程：接好输入输出、设上限、降权，然后 exec；失败时把 errno 写进 report_fd */
static void exec_child(const struct options *options, char **argv, const char *input_path,
                       int stdout_fd, int stderr_fd, int report_fd) {
    signal(SIGPIPE, SIG_DFL);
    sigset_t all;
    sigemptyset(&all);
    sigprocmask(SIG_SETMASK, &all, NULL);
    setsid();

    int input_fd = open(input_path, O_RDONLY);
    if (input_fd < 0) {
        input_fd = open("/dev/null", O_RDONLY);
    }
    if (input_fd < 0 || dup2(input_fd, STDIN_FILENO) < 0 || dup2(stdout_fd, STDOUT_FILENO) < 0
            || dup2(stderr_fd, STDERR_FILENO) < 0) {
        goto fail;
    }
    /* 其余描述符 exec 时一律关掉（内核不支持时忽略：本程序自己打开的都带 O_CLOEXEC） */
#ifdef SYS_close_range
    syscall(SYS_close_range, 3U, ~0U, 4U /* CLOSE_RANGE_CLOEXEC */);
#endif

    /* 内存不够时让内核先杀用户程序 */
    int oom_fd = open("/proc/self/oom_score_adj", O_WRONLY | O_CLOEXEC);
    if (oom_fd >= 0) {
        if (write(oom_fd, "1000", 4) < 0) {
            /* 设不上不影响运行 */
        }
        close(oom_fd);
    }

    /* CPU 时间：父进程按 10ms 轮询掐断，这里只是兜底 */
    rlim_t cpu_seconds = (rlim_t) (options->cpu_ms / 1000 + 2);
    set_limit(RLIMIT_CPU, cpu_seconds, cpu_seconds + 1);
    set_limit(RLIMIT_CORE, 0, 0);
    set_limit(RLIMIT_FSIZE, 64UL * 1024 * 1024, 64UL * 1024 * 1024);
    if (options->stack_kb > 0) {
        struct rlimit current;
        if (getrlimit(RLIMIT_STACK, &current) == 0) {
            rlim_t wanted = (rlim_t) options->stack_kb * 1024;
            if (current.rlim_max != RLIM_INFINITY && wanted > current.rlim_max) {
                wanted = current.rlim_max;
            }
            set_limit(RLIMIT_STACK, wanted, current.rlim_max);
        }
    }

    if (options->drop_privileges && geteuid() == 0) {
        if (setgroups(0, NULL) != 0 || setgid(options->gid) != 0 || setuid(options->uid) != 0) {
            goto fail;
        }
        if (getuid() != options->uid || geteuid() != options->uid) {
            errno = EPERM;
            goto fail;
        }
    }
    if (prctl(PR_SET_NO_NEW_PRIVS, 1, 0, 0, 0) != 0) {
        goto fail;
    }
    /* runner 意外退出时用户程序也跟着退出（要在降权之后设，改身份会清掉它） */
    prctl(PR_SET_PDEATHSIG, SIGKILL, 0, 0, 0);

    execvp(argv[0], argv);

fail:;
    int error = errno;
    if (write(report_fd, &error, sizeof(error)) < 0) {
        /* 父进程会把读不到当成启动成功，再看退出码 */
    }
    _exit(127);
}

static void drain(int *fd, struct buffer *buffer) {
    char chunk[READ_CHUNK];
    for (;;) {
        ssize_t count = read(*fd, chunk, sizeof(chunk));
        if (count > 0) {
            buffer_append(buffer, chunk, (size_t) count);
            continue;
        }
        if (count == 0) {
            close(*fd);
            *fd = -1;
        } else if (errno == EINTR) {
            continue;
        }
        return;
    }
}

/* 杀掉用例留下的进程：先杀进程组，在容器里再杀掉除 1 号和自己以外的全部，然后收尸 */
static void kill_leftovers(const struct options *options, pid_t group) {
    kill(-group, SIGKILL);
    int whole_container = options->kill_all && getpid() != 1 && getppid() == 0;
    if (whole_container) {
        kill(-1, SIGKILL);
    }
    long deadline = monotonic_ms() + 1000;
    for (;;) {
        pid_t pid = waitpid(-1, NULL, WNOHANG);
        if (pid > 0) {
            continue;
        }
        if (pid < 0 || !whole_container || monotonic_ms() > deadline) {
            return;
        }
        /* 还有被杀的进程没退出，稍等再收 */
        struct timespec pause = {0, 5 * 1000000L};
        nanosleep(&pause, NULL);
    }
}

static int remove_entry(const char *path, const struct stat *status, int type, struct FTW *ftw) {
    (void) status;
    (void) type;
    if (ftw->level > 0) {
        remove(path);
    }
    return 0;
}

/* 以降权后的身份清空目录（root 去掉了 CAP_FOWNER，删不了 /tmp 里别人的文件） */
static void clean_directory(const struct options *options) {
    if (options->clean_dir == NULL) {
        return;
    }
    pid_t pid = fork();
    if (pid < 0) {
        return;
    }
    if (pid == 0) {
        if (options->drop_privileges && geteuid() == 0) {
            if (setgroups(0, NULL) != 0 || setgid(options->gid) != 0 || setuid(options->uid) != 0) {
                _exit(1);
            }
        }
        nftw(options->clean_dir, remove_entry, 16, FTW_DEPTH | FTW_PHYS | FTW_MOUNT);
        _exit(0);
    }
    waitpid(pid, NULL, 0);
}

static const char *decide_status(const struct options *options, int wait_status, enum kill_reason reason,
                                 long cpu_ms, long oom_before, long oom_after, const struct buffer *out) {
    if (reason == KILL_OUTPUT || out->overflowed) {
        return "OLE";
    }
    if (reason == KILL_CPU || reason == KILL_WALL || cpu_ms > options->cpu_ms) {
        return "TLE";
    }
    if (oom_before >= 0 && oom_after > oom_before) {
        return "MLE";
    }
    if (WIFSIGNALED(wait_status)) {
        int signal_number = WTERMSIG(wait_status);
        if (signal_number == SIGXCPU) {
            return "TLE";
        }
        /* 读不到 OOM 计数时，没人发的 SIGKILL 只可能来自 OOM */
        if (signal_number == SIGKILL && (oom_before < 0 || oom_after < 0)) {
            return "MLE";
        }
        return "RE";
    }
    return WEXITSTATUS(wait_status) == 0 ? "OK" : "RE";
}

/* 跑一个用例并输出一行结果；返回是否通过（OK） */
static int run_case(const struct options *options, int index, size_t *total_output) {
    char input_path[PATH_MAX];
    char args_path[PATH_MAX];
    snprintf(input_path, sizeof(input_path), "%s/%d.in", options->case_dir, index);
    snprintf(args_path, sizeof(args_path), "%s/%d.args", options->case_dir, index);
    char *args_storage = NULL;
    char **argv = build_argv(options, args_path, &args_storage);

    size_t left = options->total_output_limit > *total_output ? options->total_output_limit - *total_output : 0;
    struct buffer out;
    struct buffer err;
    buffer_init(&out, options->output_limit < left ? options->output_limit : left);
    buffer_init(&err, options->stderr_limit);

    int out_pipe[2];
    int err_pipe[2];
    int report_pipe[2];
    if (pipe2(out_pipe, O_CLOEXEC) != 0 || pipe2(err_pipe, O_CLOEXEC) != 0
            || pipe2(report_pipe, O_CLOEXEC) != 0) {
        die("pipe2");
    }

    long oom_before = read_oom_kills();
    long started = monotonic_ms();
    pid_t pid = fork();
    if (pid < 0) {
        die("fork");
    }
    if (pid == 0) {
        exec_child(options, argv, input_path, out_pipe[1], err_pipe[1], report_pipe[1]);
    }
    close(out_pipe[1]);
    close(err_pipe[1]);
    close(report_pipe[1]);

    /* exec 成功时管道随 O_CLOEXEC 关闭，读到 0；失败时读到 errno */
    int exec_error = 0;
    ssize_t reported;
    do {
        reported = read(report_pipe[0], &exec_error, sizeof(exec_error));
    } while (reported < 0 && errno == EINTR);
    close(report_pipe[0]);
    int exec_failed = reported == (ssize_t) sizeof(exec_error);

    fcntl(out_pipe[0], F_SETFL, O_NONBLOCK);
    fcntl(err_pipe[0], F_SETFL, O_NONBLOCK);
    int out_fd = out_pipe[0];
    int err_fd = err_pipe[0];

    enum kill_reason reason = KILL_NONE;
    int exited = 0;
    int wait_status = 0;
    struct rusage usage;
    memset(&usage, 0, sizeof(usage));
    long finished = started;
    long drain_deadline = 0;

    for (;;) {
        struct pollfd fds[2];
        nfds_t count = 0;
        if (out_fd >= 0) {
            fds[count].fd = out_fd;
            fds[count].events = POLLIN;
            count++;
        }
        if (err_fd >= 0) {
            fds[count].fd = err_fd;
            fds[count].events = POLLIN;
            count++;
        }
        if (count > 0) {
            poll(fds, count, POLL_INTERVAL_MS);
        } else if (!exited) {
            struct timespec pause = {0, POLL_INTERVAL_MS * 1000000L};
            nanosleep(&pause, NULL);
        }
        if (out_fd >= 0) {
            drain(&out_fd, &out);
        }
        if (err_fd >= 0) {
            drain(&err_fd, &err);
        }

        if (!exited) {
            pid_t done = wait4(pid, &wait_status, WNOHANG, &usage);
            if (done == pid) {
                exited = 1;
                finished = monotonic_ms();
                /* 进程组里可能还有它留下的子进程拿着管道，先杀掉，再给一点时间读完 */
                kill(-pid, SIGKILL);
                drain_deadline = finished + DRAIN_GRACE_MS;
            }
        }
        if (exited) {
            if ((out_fd < 0 && err_fd < 0) || monotonic_ms() > drain_deadline) {
                break;
            }
            continue;
        }

        if (reason == KILL_NONE) {
            long now = monotonic_ms();
            if (out.overflowed) {
                reason = KILL_OUTPUT;
            } else if (now - started > options->wall_ms) {
                reason = KILL_WALL;
            } else {
                long cpu = read_process_cpu_ms(pid);
                if (cpu > options->cpu_ms) {
                    reason = KILL_CPU;
                }
            }
            if (reason != KILL_NONE) {
                kill(-pid, SIGKILL);
                kill(pid, SIGKILL);
            }
        }
    }
    if (out_fd >= 0) {
        close(out_fd);
    }
    if (err_fd >= 0) {
        close(err_fd);
    }

    kill_leftovers(options, pid);
    if (WIFSIGNALED(wait_status) && WTERMSIG(wait_status) == SIGKILL) {
        wait_for_memory_release();
    }
    long oom_after = read_oom_kills();
    for (int attempt = 0; oom_after < 0 && oom_before >= 0 && attempt < 50; attempt++) {
        struct timespec pause = {0, 2 * 1000000L};
        nanosleep(&pause, NULL);
        oom_after = read_oom_kills();
    }
    long cpu_ms = (long) (usage.ru_utime.tv_sec + usage.ru_stime.tv_sec) * 1000L
            + (long) (usage.ru_utime.tv_usec + usage.ru_stime.tv_usec) / 1000L;
    long wall_ms = finished - started;
    long memory_kb = usage.ru_maxrss;

    const char *status;
    if (exec_failed) {
        status = "SE";
        out.length = 0;
        err.length = 0;
        char message[256];
        int length = snprintf(message, sizeof(message), "cannot run %s: %s", argv[0], strerror(exec_error));
        buffer_append(&err, message, (size_t) length);
    } else {
        status = decide_status(options, wait_status, reason, cpu_ms, oom_before, oom_after, &out);
    }
    int exit_code = WIFEXITED(wait_status) ? WEXITSTATUS(wait_status) : 0;
    int signal_number = WIFSIGNALED(wait_status) ? WTERMSIG(wait_status) : 0;

    printf("{\"case\":%d,\"status\":\"%s\",\"exitCode\":%d,\"signal\":%d,\"cpuMs\":%ld,\"wallMs\":%ld,"
           "\"memoryKb\":%ld,\"stdout\":\"", index, status, exit_code, signal_number, cpu_ms, wall_ms, memory_kb);
    write_base64(&out);
    fputs("\",\"stderr\":\"", stdout);
    write_base64(&err);
    fputs("\"}\n", stdout);
    fflush(stdout);

    *total_output += out.length;
    free(out.data);
    free(err.data);
    free(argv);
    free(args_storage);
    clean_directory(options);
    return strcmp(status, "OK") == 0;
}

int main(int argc, char **argv) {
    struct options options;
    parse_options(argc, argv, &options);
    signal(SIGPIPE, SIG_IGN);
    /* 用户程序留下的孤儿进程挂到自己名下，才能在用例之间收干净 */
    prctl(PR_SET_CHILD_SUBREAPER, 1, 0, 0, 0);
    /* 同身份的进程不能 ptrace 自己（用户程序降权后本来也碰不到 root） */
    prctl(PR_SET_DUMPABLE, 0, 0, 0, 0);

    size_t total_output = 0;
    for (int index = 0; index < options.cases; index++) {
        if (!run_case(&options, index, &total_output)) {
            break;
        }
    }
    return 0;
}
