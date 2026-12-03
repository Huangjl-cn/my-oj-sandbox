FROM golang:1.25.12-alpine3.24@sha256:56961d79ea8129efddcc0b8643fd8a5416b4e6228cfd477e3fd61deb2672c587

# 判题读写库：放在 Go 的标准库目录，用户代码没有 go.mod 也能 import "oj"
COPY oj/ /usr/local/go/src/oj/

LABEL org.opencontainers.image.title="Go with the OJ I/O library" \
      org.opencontainers.image.description="Go 1.25 sandbox image with package oj (ListNode, TreeNode) in GOROOT" \
      org.opencontainers.image.version="1.25-r1"
