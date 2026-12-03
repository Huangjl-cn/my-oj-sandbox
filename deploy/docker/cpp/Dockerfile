FROM alpine:3.22.2@sha256:4b7ce07002c69e8f3d704a9c5d6fd3053be500b7f1c69fc0d80990c2ad8dd412 AS nlohmann-json-dependency

ARG NLOHMANN_JSON_VERSION=3.12.0
ARG NLOHMANN_JSON_SHA256=aaf127c04cb31c406e5b04a63f1ae89369fccde6d8fa7cdda1ed4f32dfc5de63

RUN apk add --no-cache curl && \
    mkdir -p /deps/nlohmann && \
    curl -fsSL \
        "https://github.com/nlohmann/json/releases/download/v${NLOHMANN_JSON_VERSION}/json.hpp" \
        -o /deps/nlohmann/json.hpp && \
    echo "${NLOHMANN_JSON_SHA256}  /deps/nlohmann/json.hpp" | sha256sum -c -

FROM gcc:15.3.0-trixie@sha256:486d5379b2d679f18bca957901d628952aa0ebc2d82817047bbef1dbfbc13d70

ARG NLOHMANN_JSON_VERSION=3.12.0

# 和沙箱编译命令里的一致（DockerCppCodeSandbox）：预编译头只在参数一致时才会被用上
ARG CXXFLAGS="-O2 -std=c++17"
# 让 GCC 勤回收内存：编译 nlohmann 这类重的代码时内存峰值低得多，在内存小的服务器上构建镜像也不会卡住
ARG GGC_FLAGS="--param ggc-min-expand=10 --param ggc-min-heapsize=32768"

SHELL ["/bin/bash", "-o", "pipefail", "-c"]

# nlohmann/json：读写库用它实现；以前的代码直接 include 它，也照常能编译
COPY --from=nlohmann-json-dependency /deps/nlohmann /usr/local/include/nlohmann

# 读写库 liboj.a：JSON 的解析和生成只在这里编译一次
COPY oj/include/oj/core.hpp /opt/oj/include/oj/core.hpp
COPY oj/io.cpp /tmp/oj/io.cpp
RUN mkdir -p /opt/oj/lib && \
    g++ ${CXXFLAGS} ${GGC_FLAGS} -I/opt/oj/include -c /tmp/oj/io.cpp -o /tmp/oj/io.o && \
    ar rcs /opt/oj/lib/liboj.a /tmp/oj/io.o && \
    rm -rf /tmp/oj

# bits/stdc++.h 的预编译头：编译命令用 -include 强制带上它，用户代码怎么写 include 都不用再解析标准库
# 用 -H 找到 bits/stdc++.h 的位置（输出的第一行）。用 sed 取第一行而不是 head：head 提前退出会让 g++ 失败，pipefail 下整条命令就失败了
RUN header="$(echo '#include <bits/stdc++.h>' | g++ ${CXXFLAGS} -x c++ -H -fsyntax-only - 2>&1 | sed -n '1s/^\. //p')" && \
    test -f "${header}" && \
    mkdir -p /opt/oj/pch/bits && \
    cp "${header}" /opt/oj/pch/bits/stdc++.h && \
    g++ ${CXXFLAGS} ${GGC_FLAGS} -x c++-header /opt/oj/pch/bits/stdc++.h -o /opt/oj/pch/bits/stdc++.h.gch

# 类型和 JSON 的对应关系（头文件）放在最后：以后只改它们时，上面编库和预编译头的层直接用缓存
COPY oj/include/oj/ /opt/oj/include/oj/

LABEL org.opencontainers.image.title="GCC with the OJ I/O library" \
      org.opencontainers.image.description="GCC 15 sandbox image: OJ JSON I/O library (liboj.a), precompiled bits/stdc++.h, nlohmann/json headers" \
      org.opencontainers.image.version="gcc15-r2-nlohmann-json-${NLOHMANN_JSON_VERSION}"
