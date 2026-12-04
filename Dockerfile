FROM maven:3.9-eclipse-temurin-22 AS build
WORKDIR /workspace
COPY . .
RUN mvn -B -DskipTests package

FROM eclipse-temurin:22-jre
WORKDIR /app
COPY --from=build /workspace/target/axion-auth-service-0.0.1-SNAPSHOT.jar ./app.jar
EXPOSE 24003
ENTRYPOINT ["java", "-jar", "app.jar"]
