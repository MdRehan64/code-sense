FROM eclipse-temurin:21-jdk AS builder
WORKDIR /app
COPY src ./src
COPY lib/sqlite-jdbc-3.53.4.0.jar ./lib/
RUN mkdir -p out && find src -name "*.java" > sources.txt && javac -cp lib/sqlite-jdbc-3.53.4.0.jar -d out @sources.txt

FROM eclipse-temurin:21-jdk
WORKDIR /app
# Compilers and interpreter for C, C++ and Python programs.
RUN apt-get update && apt-get install -y --no-install-recommends gcc g++ libc6-dev python3 \
    && rm -rf /var/lib/apt/lists/*
COPY --from=builder /app/out ./out
COPY --from=builder /app/lib ./lib
# Postgres driver, used when DATABASE_URL is set.
ADD https://repo1.maven.org/maven2/org/postgresql/postgresql/42.7.12/postgresql-42.7.12.jar ./lib/postgresql-42.7.12.jar
RUN mkdir -p /app/data && chmod 700 /app/data
# The server runs as root so that submitted code can be started as "nobody".
ENV SANDBOX=1
ENV DB_PATH=/app/data/smart_evaluator.db
EXPOSE 8080
CMD ["java", "-cp", "out:lib/sqlite-jdbc-3.53.4.0.jar:lib/postgresql-42.7.12.jar", "com.sce.Main"]
