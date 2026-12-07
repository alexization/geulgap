# 모듈 하나를 빌드해 실행한다. MODULE은 app 또는 mock-external.
FROM eclipse-temurin:21-jdk AS build
WORKDIR /src
COPY . .
ARG MODULE
RUN --mount=type=cache,target=/root/.gradle ./gradlew :${MODULE}:bootJar --no-daemon

FROM eclipse-temurin:21-jre
ARG MODULE
COPY --from=build /src/${MODULE}/build/libs/${MODULE}.jar /app.jar
ENTRYPOINT ["java", "-jar", "/app.jar"]
