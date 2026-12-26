FROM eclipse-temurin:21-jdk AS builder
WORKDIR /app
COPY src ./src
COPY lib/sqlite-jdbc-3.53.4.0.jar ./lib/
RUN mkdir -p out && find src -name "*.java" > sources.txt && javac -cp lib/sqlite-jdbc-3.53.4.0.jar -d out @sources.txt

FROM eclipse-temurin:21-jdk
WORKDIR /app
COPY --from=builder /app/out ./out
COPY --from=builder /app/lib ./lib
RUN mkdir -p /app/data && chmod 700 /app/data
# The server runs as root so that submitted code can be started as "nobody".
ENV SANDBOX=1
ENV DB_PATH=/app/data/smart_evaluator.db
EXPOSE 8080
CMD ["java", "-cp", "out:lib/sqlite-jdbc-3.53.4.0.jar", "com.sce.Main"]
