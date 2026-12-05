# syntax=docker/dockerfile:1
# Build from the repo root: docker build -f deploy/api/Dockerfile -t genome-browser-api .

FROM sbtscala/scala-sbt:eclipse-temurin-21.0.11_10_1.12.15_2.13.18 AS build
WORKDIR /src/backend
# Dependency layer: rebuilt only when the build definition changes.
COPY backend/build.sbt ./
COPY backend/project/build.properties backend/project/plugins.sbt backend/project/Dependencies.scala project/
RUN sbt -batch update
COPY api/openapi.yaml /src/api/openapi.yaml
COPY backend/ ./
RUN sbt -batch api/stage && chmod -R a+rX api/target/universal/stage

FROM eclipse-temurin:21.0.13.1_2-jre-resolute
RUN userdel --remove ubuntu \
 && groupadd --gid 1000 app \
 && useradd --uid 1000 --gid app --no-create-home --shell /usr/sbin/nologin app
COPY --from=build /src/backend/api/target/universal/stage/ /opt/genome-browser/
ENV HOST=0.0.0.0 PORT=8080
USER app
EXPOSE 8080
ENTRYPOINT ["/opt/genome-browser/bin/genome-browser-api"]
