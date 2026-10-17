# Both images are pinned to an exact tag and digest, so a rebuild uses the same Gradle, JDK and base OS; bump them on purpose.
FROM gradle:9.8.1-jdk21-noble@sha256:7a7d364e05518c001fbbc118424a8cdb5a2e1f1dd82116460ff82929f97aaae4 AS build
WORKDIR /src
# The Node.js that Gradle downloads for the wasm build links against libatomic, which this image lacks.
RUN apt-get update && apt-get install -y --no-install-recommends libatomic1 && rm -rf /var/lib/apt/lists/*
COPY . .
# Builds the server with the wasm web app bundled in. Needs no Android SDK.
RUN gradle :server:installDist -PbundleWeb --no-daemon

FROM eclipse-temurin:21.0.12_8-jre-noble@sha256:7739f0ffce786528961eea6bf46d9610ee968ac6127c9b2e93494757bdecce9f
COPY --from=build /src/server/build/install/server /opt/kontor
ENV KONTOR_DB=/data/kontor.db
VOLUME /data
EXPOSE 8080
CMD ["/opt/kontor/bin/server"]
