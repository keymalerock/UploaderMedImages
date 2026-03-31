FROM amazoncorretto:21.0.6-alpine3.21

LABEL maintainer="uploader-downloader"
LABEL service="uploader-service"

RUN addgroup -S appgroup && adduser -S appuser -G appgroup

WORKDIR /app

RUN mkdir -p /var/uploader-downloader/uploads && chown -R appuser:appgroup /var/uploader-downloader

COPY target/uploader-service-*.jar app.jar

RUN chown -R appuser:appgroup /app

USER appuser

EXPOSE 8081

HEALTHCHECK --interval=30s --timeout=5s --start-period=90s --retries=3 \
    CMD wget -qO- http://localhost:8081/actuator/health/liveness || exit 1

ENV SPRING_PROFILES_ACTIVE=prod

ENTRYPOINT ["java", \
    "-XX:+UseZGC", \
    "-XX:MaxRAMPercentage=75.0", \
    "-XX:+UseStringDeduplication", \
    "-XX:+ExitOnOutOfMemoryError", \
    "-Djava.security.egd=file:/dev/./urandom", \
    "-Dnetworkaddress.cache.ttl=30", \
    "-jar", "app.jar"]
