# One image recipe for every DeviceLens service (Spring Boot fat jars, built by `mvn install`).
#   docker build -f deploy/docker/Dockerfile --build-arg MODULE=services/devicelens-collector --build-arg NAME=collector -t devicelens/collector:dev .
FROM eclipse-temurin:21-jre-alpine
# lksctp-tools: libsctp for the collector mirror listeners on transport sctp (a few kB; unused elsewhere)
RUN apk add --no-cache lksctp-tools
ARG MODULE
ARG NAME
RUN addgroup -S devicelens && adduser -S -G devicelens devicelens && mkdir -p /data /state && chown devicelens:devicelens /data /state
WORKDIR /app
COPY ${MODULE}/target/devicelens-${NAME}.jar /app/app.jar
USER devicelens
# Container-aware heap: the orchestrator's memory limit decides; 75% for the heap leaves room for metaspace and buffers.
ENV JAVA_OPTS="-XX:MaxRAMPercentage=75 -XX:+UseG1GC -XX:+ExitOnOutOfMemoryError"
HEALTHCHECK --interval=10s --timeout=3s --retries=12 CMD wget -qO- http://localhost:${PORT:-8080}/actuator/health/liveness >/dev/null || exit 1
ENTRYPOINT ["sh", "-c", "exec java $JAVA_OPTS -jar /app/app.jar"]
