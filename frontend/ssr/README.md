# Unused SSR/Express server

`server.ts` here is not part of the build. It was an experiment that enabled Angular SSR in
`angular.json`, but it was never completed (no `src/main.server.ts`, no `@angular/ssr` / `express` /
`http-proxy-middleware` dependencies, and the Dockerfile serves the static bundle with nginx).

The deployed frontend is browser-only: nginx serves `dist/frontend/browser`, proxies `/api` and `/media`
to the backend, and falls back to `index.html` for deep links (see `../nginx.conf`). That is also what the
app assumes — it reads `window.isSecureContext` and `localStorage`, and streams media through nginx.

If SSR is ever wanted, it needs more than a server file: `@angular/ssr` + `express` +
`http-proxy-middleware` (and their `@types`), `src/main.server.ts`, `src/app/app.config.server.ts` with
`provideServerRendering()`, a `tsconfig.server.json`, a Node runtime in the image, and a `/media` proxy in
the Express server — plus SSR-safe guards around browser-only APIs.
