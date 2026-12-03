#!/usr/bin/env bash

set -Eeuo pipefail
IFS=$'\n\t'

SCRIPT_DIRECTORY="$(cd -- "$(dirname -- "${BASH_SOURCE[0]}")" && pwd -P)"
DOCKERFILE_DIRECTORY="${SCRIPT_DIRECTORY}/docker"

# 五种语言的镜像都由 deploy/docker/<目录>/Dockerfile 构建（基础镜像按 digest 固定）。
# 目录里的内容变了就把标签里的 r 号加一，和 Docker*CodeSandbox 里的一起改
JAVA_IMAGE="oj-code-sandbox/java:temurin25-r2"
CPP_IMAGE="oj-code-sandbox/cpp:gcc15-r2"
PYTHON_IMAGE="oj-code-sandbox/python:3.14-r2"
GO_IMAGE="oj-code-sandbox/go:1.25-r1"
NODE_IMAGE="oj-code-sandbox/node:24-r1"

# Go 的编译缓存卷，和 DockerGoCodeSandbox 里的一致
GO_CACHE_VOLUME="oj-gocache"

log() {
    printf '[oj-sandbox-images] %s\n' "$*"
}

fail() {
    printf '[oj-sandbox-images] ERROR: %s\n' "$*" >&2
    exit 1
}

require_command() {
    command -v "$1" >/dev/null 2>&1 || fail "Required command is unavailable: $1"
}

verify_platform() {
    [[ "$(uname -s)" == "Linux" ]] || fail "Sandbox images must be prepared on Linux"
    case "$(uname -m)" in
        x86_64|amd64)
            ;;
        *)
            fail "Sandbox images require x86_64; current architecture is $(uname -m)"
            ;;
    esac
}

build_image() {
    local image="$1"
    local directory="${DOCKERFILE_DIRECTORY}/$2"

    [[ -f "${directory}/Dockerfile" ]] || fail "Dockerfile is missing from ${directory}"
    log "Building ${image}"
    docker build --pull --tag "${image}" "${directory}"
}

# 预热 Go 的编译缓存：把做题常用的标准库包编译进缓存卷。缓存已经是热的时候几秒就完
warm_go_cache() {
    [[ -f "${DOCKERFILE_DIRECTORY}/go/warm.go" ]] || fail "Go warm-up program is missing from ${DOCKERFILE_DIRECTORY}/go"
    log "Warming the Go build cache in volume ${GO_CACHE_VOLUME}"
    docker volume create "${GO_CACHE_VOLUME}" >/dev/null
    docker run --rm -i --network none --memory 512m --memory-swap 512m \
        -v "${GO_CACHE_VOLUME}:/tmp/go-build" -e GOCACHE=/tmp/go-build -e HOME=/tmp \
        --entrypoint sh "${GO_IMAGE}" \
        -c 'mkdir -p /tmp/warm && cat > /tmp/warm/main.go && cd /tmp/warm && go build -ldflags="-s -w" -o main main.go' \
        < "${DOCKERFILE_DIRECTORY}/go/warm.go"
}

main() {
    local required_images=(
        "${JAVA_IMAGE}"
        "${CPP_IMAGE}"
        "${GO_IMAGE}"
        "${PYTHON_IMAGE}"
        "${NODE_IMAGE}"
    )
    local missing_images=()

    require_command docker
    require_command uname
    verify_platform
    docker info >/dev/null 2>&1 \
        || fail "Cannot access Docker Engine; run with sudo or grant access to the Docker socket"

    local image
    for image in "${required_images[@]}"; do
        if ! docker image inspect "${image}" >/dev/null 2>&1; then
            missing_images+=("${image}")
        fi
    done

    if [[ "${#missing_images[@]}" -eq 0 ]]; then
        log "All required sandbox images already exist; skipping builds and downloads"
    else
        printf '[oj-sandbox-images] Missing images:\n' >&2
        printf '  %s\n' "${missing_images[@]}" >&2

        # 一个一个构建：C++ 镜像要编译读写库和预编译头，内存小的服务器上不要和别的构建同时跑
        docker image inspect "${JAVA_IMAGE}" >/dev/null 2>&1 || build_image "${JAVA_IMAGE}" java
        docker image inspect "${CPP_IMAGE}" >/dev/null 2>&1 || build_image "${CPP_IMAGE}" cpp
        docker image inspect "${PYTHON_IMAGE}" >/dev/null 2>&1 || build_image "${PYTHON_IMAGE}" python
        docker image inspect "${GO_IMAGE}" >/dev/null 2>&1 || build_image "${GO_IMAGE}" go
        docker image inspect "${NODE_IMAGE}" >/dev/null 2>&1 || build_image "${NODE_IMAGE}" javascript
    fi

    warm_go_cache

    docker image inspect "${required_images[@]}" >/dev/null
    log "All required sandbox images are ready"
    printf '  %s\n' "${required_images[@]}"
}

main "$@"
