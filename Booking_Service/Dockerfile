# syntax=docker/dockerfile:1
# Packages the jar that CI built and tested (mvn -B package) instead of compiling again inside Docker:
# the image contains exactly the verified artifact. Build from the repository root first:
#   mvn -B -DskipTests package && docker build -t hotel-booking/booking-service Booking_Service
FROM eclipse-temurin:21-jre-alpine AS extract
WORKDIR /build
COPY target/booking-service.jar app.jar
# Spring Boot layered extraction: dependencies change rarely, so their layer is cached between builds
RUN java -Djarmode=tools -jar app.jar extract --layers --launcher --destination extracted

FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S -G app -H -s /sbin/nologin app
WORKDIR /app
COPY --from=extract --chown=app:app /build/extracted/dependencies/ ./
COPY --from=extract --chown=app:app /build/extracted/spring-boot-loader/ ./
COPY --from=extract --chown=app:app /build/extracted/snapshot-dependencies/ ./
COPY --from=extract --chown=app:app /build/extracted/application/ ./
USER app
EXPOSE 8081
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
