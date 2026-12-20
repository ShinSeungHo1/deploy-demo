# JAR는 Jenkins(또는 ./gradlew bootJar)가 먼저 만들고, 여기서는 완성된 JAR만 담는다.
# 빌드: 프로젝트 최상위에서  docker build -t <계정>/deploy-demo:<태그> .
FROM eclipse-temurin:17-jre

WORKDIR /app

# root가 아닌 전용 계정으로 실행 (컨테이너가 뚫려도 root 권한은 넘겨주지 않기)
RUN useradd --system --uid 10001 app

COPY build/libs/app.jar app.jar

USER 10001
EXPOSE 8080

# 컨테이너 memory limit의 75%까지만 힙으로 쓰기
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
