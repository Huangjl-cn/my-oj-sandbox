FROM maven:3.9.16-eclipse-temurin-25-alpine@sha256:af1e0b9de1a3617dc13eaff61b7ff92118c0051855eac223d8d3d9acb9848d4f AS gson-dependency

ARG GSON_VERSION=2.14.0

RUN mvn -q dependency:get \
        -Dartifact=com.google.code.gson:gson:${GSON_VERSION} && \
    mkdir -p /deps && \
    cp /root/.m2/repository/com/google/code/gson/gson/${GSON_VERSION}/gson-${GSON_VERSION}.jar \
        /deps/gson.jar

FROM eclipse-temurin:25.0.3_9-jdk-alpine-3.23@sha256:5ecfde8e5ecde5954ea3721155b345ef56c1d579b940c761318ad4c05959a151

ARG GSON_VERSION=2.14.0

COPY --from=gson-dependency /deps/gson.jar /opt/libs/gson.jar

# 判题读写库：链表 oj.io.ListNode、二叉树 oj.io.TreeNode，以及认得它们的 Gson（oj.io.Json.gson()）
COPY oj-io/ /tmp/oj-io/
RUN mkdir -p /tmp/oj-io/classes && \
    javac -encoding UTF-8 -cp /opt/libs/gson.jar -d /tmp/oj-io/classes /tmp/oj-io/oj/io/*.java && \
    jar cf /opt/libs/oj-io.jar -C /tmp/oj-io/classes . && \
    rm -rf /tmp/oj-io

# AOT 缓存（JDK 25）：训练程序按模板的方式读写一遍，把 JDK 和 Gson 用到的类提前加载、链接好，
# 运行时用户程序启动快得多。缓存和这里的 JDK、Gson、训练 jar 绑定，镜像重建时跟着重新生成。
# 运行时（DockerJavaCodeSandbox）的类路径必须以训练时的类路径开头，GC 也要一致；对不上时 JVM 不用缓存，照常运行。
COPY aot/ /tmp/aot/
RUN mkdir -p /opt/oj /tmp/aot/classes && \
    javac -encoding UTF-8 -cp /opt/libs/gson.jar:/opt/libs/oj-io.jar -d /tmp/aot/classes /tmp/aot/oj/aot/Train.java && \
    jar cf /opt/oj/oj-aot.jar -C /tmp/aot/classes . && \
    java -XX:AOTCacheOutput=/opt/oj/app.aot -XX:+UseSerialGC \
        -cp /opt/libs/gson.jar:/opt/libs/oj-io.jar:/opt/oj/oj-aot.jar oj.aot.Train < /tmp/aot/train.in > /dev/null && \
    javac -J-XX:AOTCacheOutput=/opt/oj/javac.aot -J-XX:+UseSerialGC \
        -encoding UTF-8 -cp /opt/libs/gson.jar:/opt/libs/oj-io.jar -d /tmp/aot/javac-out /tmp/aot/oj/aot/Train.java && \
    test -s /opt/oj/app.aot && test -s /opt/oj/javac.aot && \
    rm -rf /tmp/aot

LABEL org.opencontainers.image.title="Eclipse Temurin with Gson and AOT caches" \
      org.opencontainers.image.description="Java 25 sandbox image: Gson and the OJ I/O library (ListNode, TreeNode) in /opt/libs, AOT caches for the JVM and javac in /opt/oj" \
      org.opencontainers.image.version="temurin25-r2-gson-${GSON_VERSION}"
