FROM maven:3.10.0-eclipse-temurin-27 AS builder
WORKDIR /app

COPY pom.xml .
RUN mvn -q -DskipTests dependency:go-offline

COPY src ./src
RUN mvn -q -DskipTests package

FROM eclipse-temurin:25-jre
WORKDIR /opt/arc-agent-openldap
COPY --from=builder /app/target/arc-agent-openldap-*.jar app.jar

ENV JAVA_OPTS=""
ENTRYPOINT ["sh", "-c", "java $JAVA_OPTS -jar /opt/arc-agent-openldap/app.jar"]
