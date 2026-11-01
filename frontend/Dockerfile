# syntax=docker/dockerfile:1
# ---------------------------------------------------------------------------
# Sunset Vlogs — frontend image
#   Angular production bundle served by nginx, which proxies /api and /media
#   to the backend service and handles SPA deep links.
# ---------------------------------------------------------------------------

# -------------------------------------------------------------- UI build
FROM node:22-alpine AS build
ENV NODE_OPTIONS=--max-old-space-size=1024
WORKDIR /ui
COPY package.json package-lock.json ./
RUN npm ci --no-audit --no-fund
# Only the inputs Angular needs, so editing nginx.conf does not rebuild the UI.
COPY angular.json tsconfig.json tsconfig.app.json tsconfig.spec.json ./
COPY public ./public
COPY src ./src
RUN npm run build

# ---------------------------------------------------------------- runtime
FROM nginx:1.27-alpine

ARG VERSION=1.0.0
LABEL org.opencontainers.image.title="sunset-vlog-frontend" \
      org.opencontainers.image.version="${VERSION}"

COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /ui/dist/frontend/browser /usr/share/nginx/html

EXPOSE 8080

HEALTHCHECK --interval=30s --timeout=5s --start-period=10s --retries=3 \
    CMD wget -qO- http://127.0.0.1:8080/healthz >/dev/null || exit 1
