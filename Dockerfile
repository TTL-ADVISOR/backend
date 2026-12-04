# 1) 빌드: Gradle로 실행 가능한 jar를 만든다 (테스트는 CI·로컬에서 따로 돈다)
FROM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app
# 의존성 층을 먼저 만들어, 소스만 바뀌면 다시 받지 않게 한다
COPY gradlew settings.gradle build.gradle ./
COPY gradle gradle
RUN ./gradlew --no-daemon dependencies > /dev/null
COPY src src
RUN ./gradlew --no-daemon bootJar -x test \
    && cp "$(ls build/libs/*.jar | grep -v -- '-plain' | head -n 1)" app.jar

# 2) 실행: JRE만 담고 일반 사용자로 돌린다
FROM eclipse-temurin:21-jre-alpine
RUN addgroup -S app && adduser -S app -G app
WORKDIR /app
COPY --from=build /app/app.jar app.jar
USER app
EXPOSE 8080
# DB 접속은 DB_HOST, DB_PORT, DB_NAME, DB_USERNAME, DB_PASSWORD 환경 변수로 바꾼다 (README 참고)
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
