# Sunset Vlogs — frontend

Angular 20 application (standalone components, signals, SCSS design system) for the Sunset Vlogs archive.

The full documentation, feature list and backend setup live in [`../README.md`](../README.md).

## Development

```bash
npm install
npm start        # http://localhost:4200, proxies /api and /media to :8080
```

The dev server uses `proxy.conf.json`; start the Quarkus backend first (`cd ../backend && mvn quarkus:dev`).

## Production build

```bash
npm run build
```

The bundle lands in `dist/frontend/browser`. `../scripts/build.ps1` copies it into the backend's
`META-INF/resources` and packages a single runnable jar.

## Structure

```
src/app/
├── core/       models, API client, auth service/guard/interceptor, toasts, formatters
├── pages/      login · home (mosaic) · folders · import · watch (vertical feed) · admin
├── shared/     icon set, video card, metadata editor, dialogs, hosts
└── app.*       shell (sidebar/mobile nav) and routing
```
