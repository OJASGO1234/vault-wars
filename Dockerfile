# ---- build stage ----
FROM maven:3.9-eclipse-temurin-17 AS build
WORKDIR /build
# Dependency-cache trick: pom.xml alone first, so this layer is reused until the pom changes.
COPY pom.xml .
RUN mvn -B -ntp dependency:go-offline
COPY src ./src
RUN mvn -B -ntp -DskipTests package

# ---- run stage ----
FROM eclipse-temurin:17-jre
RUN useradd --system --uid 1001 --no-create-home app
WORKDIR /app
COPY --from=build /build/target/vault-wars-*.jar app.jar
USER app
EXPOSE 8080
# Tuned for a 512 MB container.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=70 -XX:+UseSerialGC -Xss512k -XX:TieredStopAtLevel=1 -XX:+ExitOnOutOfMemoryError"
# SPRING_PROFILES_ACTIVE (e.g. "render") and PORT come from the environment; Spring reads them natively.
ENTRYPOINT ["java", "-jar", "/app/app.jar"]
