# Packages the jar already built and verified by Maven (build once, package later): no compilation here.
# Build context is services/notification-service; see scripts/build-images.sh.
# Pinned by digest (multi-arch index of eclipse-temurin:21-jre-ubi9-minimal: Ubuntu's glibc has an unfixed-in-image HIGH CVE); Dependabot keeps it current.
ARG JAVA_IMAGE=eclipse-temurin:21-jre-ubi9-minimal@sha256:f59cd3fc8b72422354dc7d18371360e07eed9bd9848625003544d2605454a44f

FROM ${JAVA_IMAGE} AS extract
WORKDIR /build
ARG JAR_FILE
COPY ${JAR_FILE} application.jar
RUN java -Djarmode=tools -jar application.jar extract --layers --destination extracted

FROM ${JAVA_IMAGE}
ARG IMAGE_SOURCE=""
ARG IMAGE_REVISION=""
ARG IMAGE_VERSION=""
ARG IMAGE_CREATED=""
LABEL org.opencontainers.image.title="notification-service" \
      org.opencontainers.image.source="${IMAGE_SOURCE}" \
      org.opencontainers.image.revision="${IMAGE_REVISION}" \
      org.opencontainers.image.version="${IMAGE_VERSION}" \
      org.opencontainers.image.created="${IMAGE_CREATED}"

# The pinned base still ships sqlite-libs 3.34.1-12 (HIGH CVE-2026-154739/154740, fixed in -13). Upgrade only
# that package until Temurin rebuilds the base; drop this RUN once a newer digest is clean.
RUN microdnf upgrade -y sqlite-libs \
 && microdnf clean all

# Fixed uid/gid so volume and Kubernetes-style securityContext rules stay predictable.
RUN groupadd --system --gid 10001 app \
 && useradd --system --uid 10001 --gid 10001 --no-create-home --shell /usr/sbin/nologin app
WORKDIR /application

# Layers from `list-layers`, least to most volatile, so a code change only rewrites the last one.
COPY --from=extract --chown=10001:10001 /build/extracted/dependencies/ ./
COPY --from=extract --chown=10001:10001 /build/extracted/spring-boot-loader/ ./
COPY --from=extract --chown=10001:10001 /build/extracted/snapshot-dependencies/ ./
COPY --from=extract --chown=10001:10001 /build/extracted/application/ ./

USER 10001:10001
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
EXPOSE 8084 8085
# Exec form: the JVM is PID 1 and receives SIGTERM for the graceful shutdown.
ENTRYPOINT ["java", "-jar", "application.jar"]
