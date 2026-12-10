# ---- Stage 1: Build ----
# The official openjdk images were removed from Docker Hub; Eclipse Temurin is the maintained
# OpenJDK build. JDK 17 matches the Kotlin toolchain in build.gradle.
FROM eclipse-temurin:17-jdk AS build

WORKDIR /app

# Copy Gradle files and source code
COPY . .

# Build the Ktor application using Gradle
RUN ./gradlew clean installDist --no-daemon

# ---- Stage 2: Run ----
# Only a JRE is needed to run the app, which keeps the image smaller.
FROM eclipse-temurin:17-jre

WORKDIR /app

# Copy the built application from the build stage
COPY --from=build /app/build/install/scottish-stv-api /app

# Expose the Ktor app port
EXPOSE 8080

# Run the Ktor app
CMD ["./bin/scottish-stv-api"]
