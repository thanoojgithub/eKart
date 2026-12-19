FROM gradle:9.4.1-jdk21 AS build
WORKDIR /workspace
COPY . .
ARG SERVICE
RUN gradle --no-daemon :${SERVICE}:bootJar

FROM eclipse-temurin:21-jre-alpine
WORKDIR /app
ARG SERVICE
COPY --from=build /workspace/${SERVICE}/build/libs/${SERVICE}-1.0.0.jar /app/app.jar
USER 10001:10001
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-XX:+ExitOnOutOfMemoryError", "-jar", "/app/app.jar"]
