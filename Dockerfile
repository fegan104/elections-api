# Use an OpenJDK image as the base
FROM openjdk:17-jdk-slim AS build

# Set the working directory inside the container
WORKDIR /app

# Copy Gradle/Maven files and source code
COPY . .

# Build the Ktor application using Gradle
RUN ./gradlew clean installDist

# ---- Stage 2: Run ----
FROM openjdk:17-jdk-slim

# Set the working directory for the app
WORKDIR /app

# Copy the built application from the build stage
COPY --from=build /app/build/install/scottish-stv-api /app

# Expose the Ktor app port
EXPOSE 8080

# Run the Ktor app
CMD ["./bin/scottish-stv-api"]
