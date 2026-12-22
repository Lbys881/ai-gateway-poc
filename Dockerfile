FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /app
COPY pom.xml .
COPY src ./src
RUN mvn package -DskipTests -q

FROM eclipse-temurin:17-jre-alpine
WORKDIR /app

# 创建数据目录（SQLite DB 持久化）
RUN mkdir -p /app/data

COPY --from=build /app/target/ai-gateway-poc-0.1.0.jar app.jar

# 默认配置
ENV JAVA_OPTS="-Xms256m -Xmx512m"
ENV DEEPLYSEEK_KEY="" \
    OPENAI_KEY="" \
    DASHSCOPE_KEY="" \
    AUDIT_SQLITE_PATH="data/audit.db"

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --retries=3 \
    CMD wget -qO- http://localhost:8080/v1/admin/overview || exit 1

ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar app.jar"]
