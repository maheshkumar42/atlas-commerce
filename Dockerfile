# Builds one service: docker build --build-arg SERVICE=core .
FROM eclipse-temurin:25-jdk AS build
ARG SERVICE
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY platform platform
COPY test-support test-support
COPY core core
COPY notification-service notification-service
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -pl "$SERVICE" -am package -DskipTests \
    && java -Djarmode=tools -jar "$SERVICE"/target/atlas-*.jar extract --layers --destination extracted --application-filename app.jar

FROM eclipse-temurin:25-jre
WORKDIR /app
RUN useradd --system --no-create-home atlas
COPY --from=build /build/extracted/dependencies/ ./
COPY --from=build /build/extracted/spring-boot-loader/ ./
COPY --from=build /build/extracted/snapshot-dependencies/ ./
COPY --from=build /build/extracted/application/ ./
USER atlas
EXPOSE 8080
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-jar", "app.jar"]
