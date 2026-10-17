FROM gradle:9.8.1-jdk21 AS build
WORKDIR /src
COPY . .
# Builds the server with the wasm web app bundled in. Needs no Android SDK.
RUN gradle :server:installDist -PbundleWeb --no-daemon

FROM eclipse-temurin:21-jre-noble
COPY --from=build /src/server/build/install/server /opt/kontor
ENV KONTOR_DB=/data/kontor.db
VOLUME /data
EXPOSE 8080
CMD ["/opt/kontor/bin/server"]
