FROM ubuntu:24.04

ARG DEBIAN_FRONTEND=noninteractive

ENV PYTHONUNBUFFERED=1 \
    PYTHONDONTWRITEBYTECODE=1 \
    PYTHONPATH=/opt/sandbox-runtime \
    PATH=/opt/sandbox-runtime/venv/bin:/usr/local/sbin:/usr/local/bin:/usr/sbin:/usr/bin:/sbin:/bin \
    SANDBOX_BASE_DIR=/workspace \
    SANDBOX_HOST=0.0.0.0 \
    SANDBOX_PORT=8888 \
    SANDBOX_DEFAULT_TIMEOUT_SECONDS=300 \
    SANDBOX_MAX_TIMEOUT_SECONDS=900 \
    SANDBOX_CLEANUP_TIMEOUT_SECONDS=5 \
    SANDBOX_MAX_OUTPUT_BYTES=10485760 \
    SANDBOX_MAX_UPLOAD_BYTES=209715200 \
    JAVA_HOME=/usr/lib/jvm/java-21-openjdk-amd64 \
    MAVEN_CONFIG=/tmp/.m2 \
    NPM_CONFIG_CACHE=/tmp/.npm \
    HOME=/tmp

RUN set -eux; \
    if [ -f /etc/apt/sources.list.d/ubuntu.sources ]; then \
        sed -i 's|archive.ubuntu.com/ubuntu|mirrors.cloud.tencent.com/ubuntu|g' /etc/apt/sources.list.d/ubuntu.sources; \
        sed -i 's|security.ubuntu.com/ubuntu|mirrors.cloud.tencent.com/ubuntu|g' /etc/apt/sources.list.d/ubuntu.sources; \
    fi; \
    if [ -f /etc/apt/sources.list ]; then \
        sed -i 's|archive.ubuntu.com/ubuntu|mirrors.cloud.tencent.com/ubuntu|g' /etc/apt/sources.list; \
        sed -i 's|security.ubuntu.com/ubuntu|mirrors.cloud.tencent.com/ubuntu|g' /etc/apt/sources.list; \
    fi; \
    apt-get \
        -o Acquire::Retries=5 \
        -o Acquire::http::Timeout=30 \
        update; \
    apt-get install -y --no-install-recommends \
        bash \
        build-essential \
        ca-certificates \
        coreutils \
        curl \
        file \
        findutils \
        git \
        grep \
        gzip \
        jq \
        less \
        make \
        maven \
        nodejs \
        npm \
        openjdk-21-jdk-headless \
        python3 \
        python3-pip \
        python3-venv \
        psmisc \
        procps \
        ripgrep \
        sed \
        tar \
        tini \
        unzip \
        wget \
        zip \
    && apt-get clean \
    && rm -rf /var/lib/apt/lists/*

RUN python3 -m venv /opt/sandbox-runtime/venv \
    && /opt/sandbox-runtime/venv/bin/pip install --no-cache-dir \
        --index-url https://mirrors.cloud.tencent.com/pypi/simple \
        --trusted-host mirrors.cloud.tencent.com \
        fastapi==0.116.1 \
        uvicorn==0.35.0 \
        python-multipart==0.0.20

RUN useradd \
        --uid 10001 \
        --create-home \
        --home-dir /home/sandbox \
        --shell /bin/bash \
        sandbox \
    && mkdir -p /workspace /tmp/.m2 /tmp/.npm \
    && chown -R sandbox:sandbox /workspace /opt/sandbox-runtime /home/sandbox

COPY --chown=sandbox:sandbox server.py /opt/sandbox-runtime/server.py

USER 10001
WORKDIR /opt/sandbox-runtime

EXPOSE 8888

HEALTHCHECK --interval=10s --timeout=3s --start-period=5s --retries=3 \
    CMD python -c "import urllib.request; urllib.request.urlopen('http://127.0.0.1:8888/healthz', timeout=2).read()" || exit 1

ENTRYPOINT ["/usr/bin/tini", "--"]
CMD ["python", "-m", "uvicorn", "server:app", "--host", "0.0.0.0", "--port", "8888", "--workers", "1"]
