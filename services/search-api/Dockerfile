# syntax=docker/dockerfile:1
FROM gradle:8.9-jdk21 AS build
WORKDIR /workspace
COPY build.gradle settings.gradle ./
COPY src ./src
RUN gradle --no-daemon shadowJar

FROM eclipse-temurin:21-jre
WORKDIR /app
COPY --from=build /workspace/build/libs/search-api-all.jar /app/app.jar
ENV GRPC_PORT=9090 OS_HOST=opensearch OS_PORT=9200 REDIS_URL=redis://redis:6379
ENTRYPOINT ["java","-jar","/app/app.jar"]