FROM eclipse-temurin:17-jdk-jammy AS build
WORKDIR /build
COPY gradlew build.gradle.kts settings.gradle.kts ./
COPY gradle ./gradle
COPY src ./src
RUN ./gradlew --no-daemon bootJar

FROM eclipse-temurin:17-jre-jammy
RUN groupadd --system ticket && useradd --system --gid ticket --no-create-home ticket
WORKDIR /app
COPY --from=build --chown=ticket:ticket /build/build/libs/*.jar app.jar
USER ticket
EXPOSE 8080
ENTRYPOINT ["java", "-jar", "app.jar"]
