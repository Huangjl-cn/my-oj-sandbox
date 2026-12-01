#!/usr/bin/env bash
# 构建静态链接的 oj-runner（runner/build/oj-runner）：本机有能静态链接的 gcc 就直接编，
# 没有就用 C++ 语言镜像同一个 gcc 镜像来编。静态链接后不依赖镜像里的 C 库，五种语言的容器都能直接用。
set -Eeuo pipefail
IFS=$'\n\t'

RUNNER_DIRECTORY="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
OUTPUT="${RUNNER_DIRECTORY}/build/oj-runner"
GCC_IMAGE="gcc:15.3.0-trixie@sha256:486d5379b2d679f18bca957901d628952aa0ebc2d82817047bbef1dbfbc13d70"
CFLAGS=(-std=gnu11 -O2 -static -Wall -Wextra)

log() {
    printf '[oj-runner-build] %s\n' "$*"
}

can_link_statically() {
    command -v gcc >/dev/null 2>&1 || return 1
    printf 'int main(void) { return 0; }\n' | gcc -static -x c - -o /dev/null >/dev/null 2>&1
}

mkdir -p -- "${RUNNER_DIRECTORY}/build"
if can_link_statically; then
    log "Building with $(gcc --version | head -n 1)"
    gcc "${CFLAGS[@]}" -o "${OUTPUT}" "${RUNNER_DIRECTORY}/oj-runner.c"
else
    command -v docker >/dev/null 2>&1 || { log "ERROR: need gcc (with static libc) or docker"; exit 1; }
    log "Building in ${GCC_IMAGE}"
    docker run --rm --network none --user "$(id -u):$(id -g)" \
        -v "${RUNNER_DIRECTORY}:/src" -w /src "${GCC_IMAGE}" \
        gcc "${CFLAGS[@]}" -o build/oj-runner oj-runner.c
fi
chmod 0755 "${OUTPUT}"
log "Built ${OUTPUT}"
