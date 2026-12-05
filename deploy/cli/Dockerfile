# syntax=docker/dockerfile:1
# Build from the repo root:
#   docker build -f deploy/cli/Dockerfile -t genome-browser-cli .
#   docker build -f deploy/cli/Dockerfile --target test -t genome-browser-cli:test .

FROM sbtscala/scala-sbt:eclipse-temurin-21.0.11_10_1.12.15_2.13.18 AS build
WORKDIR /src/backend
# Same dependency layer as deploy/api/Dockerfile, so the two builds share it.
COPY backend/build.sbt ./
COPY backend/project/build.properties backend/project/plugins.sbt backend/project/Dependencies.scala project/
RUN sbt -batch update
COPY api/openapi.yaml /src/api/openapi.yaml
COPY backend/ ./
RUN sbt -batch cli/stage && chmod -R a+rX cli/target/universal/stage

# Node matches .nvmrc.
FROM node:24.21.0-trixie-slim AS jbrowse
WORKDIR /opt/jbrowse
COPY deploy/cli/jbrowse/package.json deploy/cli/jbrowse/package-lock.json ./
# package.json overrides `decompress` (4.2.1, GHSA-mp2f-45pm-3cg9, GHSA-h39j-r5qq-r9mm,
# GHSA-jwp9-9v96-94mx; no patched release exists) with its maintained fork
# npm:@xhmikosr/decompress@11.1.4 (ESM). We only run `jbrowse text-index`; only
# `jbrowse create` and `jbrowse upgrade` extract archives with decompress. If a jbrowse
# command breaks, check the override first: drop it from package.json, regenerate the
# lockfile (npm install --package-lock-only --ignore-scripts, Node per .nvmrc) and retry.
RUN npm ci --omit=dev --ignore-scripts && npm cache clean --force

FROM eclipse-temurin:21.0.13.1_2-jre-resolute AS base
RUN apt-get update \
 && apt-get install -y --no-install-recommends samtools tabix \
 && rm -rf /var/lib/apt/lists/* \
 && userdel --remove ubuntu \
 && groupadd --gid 1000 app \
 && useradd --uid 1000 --gid app --no-create-home --shell /usr/sbin/nologin app \
 && mkdir /data && chown app:app /data
COPY --from=jbrowse /usr/local/bin/node /usr/local/bin/node
COPY --from=jbrowse /opt/jbrowse/ /opt/jbrowse/
RUN ln -s /opt/jbrowse/node_modules/.bin/jbrowse /usr/local/bin/jbrowse
COPY --from=build /src/backend/cli/target/universal/stage/ /opt/genome-browser/
ENV PATH=/opt/genome-browser/bin:$PATH
COPY --chmod=755 deploy/import.sh /usr/local/bin/import.sh
WORKDIR /data
USER app
CMD ["genome-browser", "--help"]

# bats and psql for the import.sh tests (B2.6, B2.7); tests and fixtures are mounted at run time.
FROM base AS test
USER root
RUN apt-get update \
 && apt-get install -y --no-install-recommends bats bats-assert bats-support bats-file postgresql-client \
 && rm -rf /var/lib/apt/lists/*
ENV BATS_LIB_PATH=/usr/lib/bats
USER app

FROM base AS cli
