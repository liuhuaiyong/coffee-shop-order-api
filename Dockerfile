# syntax=docker/dockerfile:1
FROM maven:3.9.9-eclipse-temurin-17 AS build
WORKDIR /build
COPY pom.xml ./
RUN mvn -B -ntp dependency:go-offline
COPY src ./src
RUN mvn -B -ntp -DskipTests package

FROM eclipse-temurin:17-jre-jammy
RUN groupadd --system coffee \
    && useradd --system --create-home --home-dir /home/coffee --gid coffee coffee \
    && mkdir -p /app/data \
    && chown -R coffee:coffee /app /home/coffee
WORKDIR /app
COPY --from=build --chown=coffee:coffee /build/target/coffee-shop-backend.jar /app/app.jar
USER coffee
ENV PORT=8080 \
    SPRING_DATASOURCE_URL="jdbc:h2:rwfile:/app/data/coffee;MODE=MySQL;DATABASE_TO_LOWER=TRUE;LOCK_TIMEOUT=15000;DB_CLOSE_ON_EXIT=FALSE" \
    JAVA_TOOL_OPTIONS="-Dfile.encoding=UTF-8 -Duser.timezone=UTC"
EXPOSE 8080
VOLUME ["/app/data"]
ENTRYPOINT ["java", "-jar", "/app/app.jar"]

