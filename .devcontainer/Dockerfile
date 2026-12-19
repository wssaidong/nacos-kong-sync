# 基础镜像走 DaoCloud MCR 镜像加速;如需官方源可覆盖 BASE_IMAGE
ARG BASE_IMAGE=mcr.m.daocloud.io/devcontainers/base:ubuntu-24.04
FROM ${BASE_IMAGE}

# Ubuntu apt 国内镜像加速(阿里云),并安装 OpenJDK 21 与基础工具
RUN set -eux; \
    if [ -f /etc/apt/sources.list.d/ubuntu.sources ]; then \
      if [ "$(dpkg --print-architecture)" = "arm64" ]; then \
        sed -i -E 's#https?://ports\.ubuntu\.com/ubuntu-ports#https://mirrors.aliyun.com/ubuntu-ports#g' /etc/apt/sources.list.d/ubuntu.sources; \
      else \
        sed -i -E 's#https?://(archive|security)\.ubuntu\.com/ubuntu#https://mirrors.aliyun.com/ubuntu#g' /etc/apt/sources.list.d/ubuntu.sources; \
      fi; \
    fi; \
    apt-get update; \
    apt-get install -y --no-install-recommends openjdk-21-jdk-headless curl ca-certificates unzip; \
    rm -rf /var/lib/apt/lists/*; \
    mkdir -p /opt; \
    ln -s "$(dirname "$(dirname "$(readlink -f "$(command -v java)")")")" /opt/java-home

# DinD 容器内 Docker 镜像加速: E2E 测试启动 Kong/Nacos/PostgreSQL 时走镜像站
RUN mkdir -p /etc/docker \
    && printf '%s\n' \
      '{' \
      '  "registry-mirrors": [' \
      '    "https://docker.m.daocloud.io",' \
      '    "https://m.daocloud.io",' \
      '    "https://docker.1ms.run"' \
      '  ]' \
      '}' > /etc/docker/daemon.json

# Maven 依赖镜像加速(阿里云 public),供远程用户与 root 使用
COPY maven-settings.xml /tmp/maven-settings.xml
RUN mkdir -p /home/vscode/.m2 /root/.m2 \
    && cp /tmp/maven-settings.xml /home/vscode/.m2/settings.xml \
    && cp /tmp/maven-settings.xml /root/.m2/settings.xml \
    && chown -R vscode:vscode /home/vscode/.m2 \
    && rm -f /tmp/maven-settings.xml
