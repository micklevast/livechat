# ---- Stage 1: build the jar (like `dotnet publish` inside an SDK image) ----
FROM maven:3.9-eclipse-temurin-21 AS build
WORKDIR /app
COPY pom.xml .
RUN mvn -B -q dependency:go-offline          # cache dependencies in their own layer
COPY src ./src
RUN mvn -B -q -DskipTests package

# ---- Stage 2: small runtime image (like the aspnet runtime image) ----
FROM eclipse-temurin:21-jre
WORKDIR /app
RUN useradd --system --uid 10001 appuser
COPY --from=build /app/target/livechat.jar app.jar
USER appuser

# Memory-friendly JVM flags for small free-tier containers (512 MB).
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=65 -XX:+UseSerialGC -Xss512k -XX:TieredStopAtLevel=1"
ENV SPRING_PROFILES_ACTIVE=prod
ENV SPRING_MAIN_LAZY_INITIALIZATION=true

EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
