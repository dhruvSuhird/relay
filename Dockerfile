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
# A number needs no entry in /etc/passwd. The files stay owned by root, so the app can't change them.
USER 10001
EXPOSE 8080
# Java's default is a quarter of the container's memory. The rest is for threads and buffers.
ENV JAVA_TOOL_OPTIONS="-XX:MaxRAMPercentage=50"
ENTRYPOINT ["java", "-jar", "relay.jar"]
