ARG JAVA_BASE_IMAGE=m.daocloud.io/docker.io/library/eclipse-temurin:21-jre
FROM ${JAVA_BASE_IMAGE}

ARG SERVICE
ARG JAR_FILE

RUN ln -sf /opt/java/openjdk/bin/java /usr/bin/java \
    && useradd --uid 10001 --create-home --shell /usr/sbin/nologin app \
    && mkdir -p /app /work \
    && chown -R app:app /app /work

COPY ${JAR_FILE} /app/${SERVICE}.jar

USER 10001:10001
WORKDIR /work

ENTRYPOINT ["/bin/sh", "-c", "exec /usr/bin/java -jar /app/${SERVICE}.jar"]
