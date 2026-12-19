# Build the architecture-neutral JAR on the Buildx host. This avoids emulating
# the complete Maven build when the target image is linux/riscv64.
FROM --platform=$BUILDPLATFORM eclipse-temurin:21-jdk-alpine AS build
WORKDIR /app

# Cache dependencies
COPY pom.xml .
COPY dshhub-domain/pom.xml dshhub-domain/
COPY dshhub-auth/pom.xml dshhub-auth/
COPY dshhub-search/pom.xml dshhub-search/
COPY dshhub-infra/pom.xml dshhub-infra/
COPY dshhub-storage/pom.xml dshhub-storage/
COPY dshhub-notification/pom.xml dshhub-notification/
COPY dshhub-app/pom.xml dshhub-app/
COPY mvnw .
COPY .mvn .mvn
RUN --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml,required=false \
    ./mvnw dependency:go-offline -B

COPY . .
# The shared build context permits target/ for Dockerfile.dev. Recompile
# from source here instead of reusing host build outputs copied above.
RUN --mount=type=secret,id=maven_settings,target=/root/.m2/settings.xml,required=false \
    ./mvnw clean package -DskipTests -B

# ---- Runtime Stage ----
# The Noble variant publishes a linux/riscv64 image; the Alpine JRE currently
# used by this project is limited to amd64 and arm64.
FROM eclipse-temurin:21-jre-noble
# Keep the Alpine image's numeric IDs so existing storage volumes remain writable.
RUN apt-get update && \
    apt-get install -y --no-install-recommends wget && \
    rm -rf /var/lib/apt/lists/* && \
    groupadd --system --gid 101 app && \
    useradd --system --uid 100 --gid app --create-home app
WORKDIR /app

COPY --from=build /app/dshhub-app/target/*.jar app.jar

# Create storage directory and set permissions
RUN mkdir -p /var/lib/dshhub/storage && \
    chown -R app:app /app /var/lib/dshhub/storage

USER app

EXPOSE 8080
HEALTHCHECK --interval=10s --timeout=3s --start-period=60s --retries=12 \
  CMD wget -qO- http://localhost:8080/actuator/health || exit 1

ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75.0", "-jar", "app.jar"]
