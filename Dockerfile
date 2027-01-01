# Builds one service: docker build --build-arg SERVICE=core .
# Java programs run on every processor, so only the last part exists for each kind of computer.
FROM --platform=$BUILDPLATFORM eclipse-temurin:25-jdk AS build
ARG SERVICE
WORKDIR /build
COPY .mvn .mvn
COPY mvnw pom.xml ./
COPY platform platform
COPY test-support test-support
COPY gateway gateway
COPY core core
COPY notification-service notification-service
COPY payment-service payment-service
COPY fulfillment-service fulfillment-service
COPY catalog-service catalog-service
COPY inventory-service inventory-service
COPY identity-service identity-service
RUN --mount=type=cache,target=/root/.m2 ./mvnw -B -q -pl "$SERVICE" -am package -DskipTests \
    && java -Djarmode=tools -jar "$SERVICE"/target/atlas-*.jar extract --layers --destination extracted --application-filename app.jar

FROM eclipse-temurin:25-jre
WORKDIR /app
COPY --from=build /build/extracted/dependencies/ ./
COPY --from=build /build/extracted/spring-boot-loader/ ./
COPY --from=build /build/extracted/snapshot-dependencies/ ./
COPY --from=build /build/extracted/application/ ./
# A number, so that Kubernetes can see that this is not root. The user needs no name.
USER 10001:10001
# Every service has its own container, so all can use the same port.
ENV SERVER_PORT=8080
EXPOSE 8080
HEALTHCHECK --interval=5s --timeout=3s --start-period=60s --retries=3 \
    CMD ["bash", "-c", "exec 3<>/dev/tcp/localhost/8080 && printf 'GET /actuator/health/readiness HTTP/1.0\\r\\n\\r\\n' >&3 && grep -q '\"UP\"' <&3"]
# After 5 seconds, a service knows that there are more or fewer copies of another one.
ENTRYPOINT ["java", "-XX:MaxRAMPercentage=75", "-Dsun.net.inetaddr.ttl=5", "-jar", "app.jar"]
