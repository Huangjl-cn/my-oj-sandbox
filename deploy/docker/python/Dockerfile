FROM python:3.14.6-alpine3.24@sha256:26730869004e2b9c4b9ad09cab8625e81d256d1ce97e72df5520e806b1709f92

# 判题读写库：from oj import ListNode, TreeNode
COPY oj/ /usr/local/lib/python3.14/site-packages/oj/

# 官方镜像不带标准库的 .pyc，容器的根文件系统又是只读的，每次运行都要重新编译用到的模块。
# 构建时编好（连同上面的 oj），运行时直接用（沙箱运行时不能设置 PYTHONPYCACHEPREFIX，否则 Python 不读这里的 .pyc）
RUN python -m compileall -q -j 0 /usr/local/lib/python3.14

LABEL org.opencontainers.image.title="Python with a precompiled standard library and the OJ I/O library" \
      org.opencontainers.image.description="Python 3.14 sandbox image: standard library compiled to .pyc, oj package (ListNode, TreeNode)" \
      org.opencontainers.image.version="3.14-r2"
