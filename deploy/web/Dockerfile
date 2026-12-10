# syntax=docker/dockerfile:1
# Build context is the repo root.
# Same Node as .nvmrc.
FROM node:24.21.0-trixie-slim AS build
WORKDIR /src/frontend
COPY frontend/package.json frontend/package-lock.json frontend/.npmrc ./
RUN npm ci --ignore-scripts
COPY api/openapi.yaml /src/api/openapi.yaml
COPY frontend/ ./
# prebuild generates src/api/schema.d.ts
RUN npm run build

FROM nginx:1.30.9-alpine3.24
RUN apk add --no-cache openssl && rm /etc/nginx/conf.d/default.conf
ENV HSTS_MAX_AGE=31536000
COPY deploy/web/templates/ /etc/nginx/templates/
COPY --chmod=755 deploy/web/30-check-env.sh deploy/web/40-tls-cert.sh /docker-entrypoint.d/
COPY --from=build /src/frontend/dist/ /usr/share/nginx/html/
