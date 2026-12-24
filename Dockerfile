# Copies the jar that Maven has built and tested, so run ./mvnw package first.
FROM eclipse-temurin:21.0.13.1_2-jre-noble AS unpack
WORKDIR /unpack
COPY target/relay-*.jar relay.jar
RUN java -Djarmode=tools -jar relay.jar extract --layers --destination layers

FROM eclipse-temurin:21.0.13.1_2-jre-noble
WORKDIR /app
# One layer each, rarest changes first. A new version of Relay only replaces the last, small one.
COPY --from=unpack /unpack/layers/dependencies/ ./
COPY --from=unpack /unpack/layers/spring-boot-loader/ ./
COPY --from=unpack /unpack/layers/snapshot-dependencies/ ./
COPY --from=unpack /unpack/layers/application/ ./
# Numbers need no entry in /etc/passwd. The files stay owned by root, so the app can't change them.
USER 10001:10001
# 8081 is only for health checks and metrics, so don't publish it.
EXPOSE 8080 8081
# The heap's share of the container's memory. Classes, compiled code and threads need up to 380 MB more
# under load, and Docker kills a container that goes over its limit, so give it at least 768 MB.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=34"
# One JSON object per line, so that a log tool can search by event, tenant or endpoint.
ENV LOGGING_STRUCTURED_FORMAT_CONSOLE=logstash
ENTRYPOINT ["java", "-jar", "relay.jar"]
