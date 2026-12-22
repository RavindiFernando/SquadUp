# syntax=docker/dockerfile:1
# One image recipe for both services. Pick one with the SERVICE build argument:
#   docker build --build-arg SERVICE=wallet-service -t squadup/wallet-service .
#   docker build --build-arg SERVICE=squad-service  -t squadup/squad-service .

# ---- build: compile the service and the platform library it depends on
FROM maven:3.9-eclipse-temurin-21 AS build
ARG SERVICE
WORKDIR /src
COPY pom.xml .
COPY platform/pom.xml platform/
COPY wallet-service/pom.xml wallet-service/
COPY squad-service/pom.xml squad-service/
COPY platform/src platform/src
COPY ${SERVICE}/src ${SERVICE}/src
# Tests run in CI with Testcontainers; the image build only packages.
RUN --mount=type=cache,target=/root/.m2 \
    mvn -B -ntp -q -pl ${SERVICE} -am package -DskipTests \
 && cp ${SERVICE}/target/${SERVICE}-*.jar /src/app.jar \
 && java -Djarmode=tools -jar /src/app.jar extract --layers --launcher --destination /src/extracted

# ---- run: JRE only, non-root, dependencies in their own layers so code changes ship small layers
FROM eclipse-temurin:21-jre-alpine
ARG SERVICE
LABEL org.opencontainers.image.title="squadup-${SERVICE}" \
      org.opencontainers.image.source="https://github.com/RavindiFernando/SquadUp"
RUN addgroup -S squadup && adduser -S -G squadup -u 10001 squadup
WORKDIR /app
COPY --from=build /src/extracted/dependencies/ ./
COPY --from=build /src/extracted/spring-boot-loader/ ./
COPY --from=build /src/extracted/snapshot-dependencies/ ./
COPY --from=build /src/extracted/application/ ./
USER 10001
ENV SPRING_PROFILES_ACTIVE=docker \
    JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=75 -XX:+ExitOnOutOfMemoryError"
ENTRYPOINT ["java", "org.springframework.boot.loader.launch.JarLauncher"]
