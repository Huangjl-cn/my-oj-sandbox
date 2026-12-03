FROM node:24.19.0-alpine3.24@sha256:d32cdf619f63fe0471182d08996dd516c6275bb5fd31ae06e55a570bd9e1ad43

# 判题读写库：放在根目录的 node_modules 里，/app/main.js 里 require("oj") 就能找到
COPY oj/ /node_modules/oj/

LABEL org.opencontainers.image.title="Node.js with the OJ I/O library" \
      org.opencontainers.image.description="Node.js 24 sandbox image with the oj module (ListNode, TreeNode) in /node_modules" \
      org.opencontainers.image.version="24-r1"
