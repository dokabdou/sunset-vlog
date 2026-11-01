# Sunset Vlogs

A private, single-user vlog archive for short (2–3 minute) clips — with optional read-only public
links for folders you choose to share.

The home page is a **mosaic** of everything filmed. Click any tile and the UI switches to a
**vertical, TikTok-style feed** that keeps scrolling through the archive, remembers where you stopped and
supports keyboard navigation. The import page turns raw files into searchable entries: every clip gets its
own thumbnail and editable title (the video date is the default), with automatic duration, resolution, tags
and folders. Folders can be published as guest links, and the admin console handles bulk import/export,
library cleanup, backups and the single administrator password.

```
Browser ──▶ frontend container (nginx :4200) ──/api + /media──▶ backend container (Quarkus :8080)
                                                                      │
                                                                      ├──▶ /data/videos    (originals)
                                                                      ├──▶ /data/thumbs    (JPEG frames via ffmpeg)
                                                                      └──▶ /data/exports   (zip archives for backup)
```

## Run it with Docker

Two images are built from two Dockerfiles and wired together by Compose:

| Container  | Image                        | Role                                                                                                                                                                                 |
| ---------- | ---------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `frontend` | `sunset-vlog-frontend:1.0.0` | nginx serving the Angular production build, proxying `/api` and `/media`, SPA deep links, Range streaming; the import page sends 4 MiB chunks so large clips survive mobile networks |
| `backend`  | `sunset-vlog-backend:1.0.0`  | Quarkus API with ffmpeg/ffprobe; owns the `/data` volume; not published by default                                                                                                   |

```bash
docker compose up -d --build
```

Then open <http://localhost:4200> and sign in:

```
username: admin
password: changeme
```

Change the password immediately in **Admin → Settings** (the UI keeps a reminder banner until you do).
Compose starts the frontend only after the backend health check passes.

Before the first start you can pick your own bootstrap password:

```bash
cp .env.example .env      # then edit VLOG_ADMIN_PASSWORD
docker compose up -d --build
```

The `.env` values are only read while the administrator account is created; after that, manage the password
in the UI.

### Deploy it to the Proxmox LXC

Production runs in a dedicated LXC behind the shared **Nginx Proxy Manager** (`10.10.10.7`), which the
Cloudflare **Proxmox-Server** tunnel publishes — no ports are opened on the router. `auto_deploy.sh` builds
both images on Windows, smoke-tests them, `docker save`s one archive, `scp`s it to the Proxmox host and
`pct push`es it into the container, where `docker load` + `docker compose` run behind a health gate.

```bash
sh auto_deploy.sh --check       # docker + SSH probe (port 2222), no build
sh auto_deploy.sh --setup-key   # once: install the SSH key, no more prompts
sh auto_deploy.sh               # build, test, ship, deploy (tag 1.0.0)
sh auto_deploy.sh --tag 1.0.1   # next version
```

Set `LXC_ID` (and, if needed, `SUBDOMAIN`, `LXC_IP`, `APP_PORT`) in the CONFIG block of
[auto_deploy.sh](auto_deploy.sh). The defaults follow the infrastructure playbook: Proxmox
`root@192.168.1.55:2222`, `/opt/sunset-vlog`, port `4200`, `sunset-vlog.abdoudiallo.fr`.
The full playbook — LXC resources, Cloudflare/NPM setup, the stacked deploy scripts and the
full-stack troubleshooting path — starts at [deploy_template/README.md](deploy_template/README.md).

First deployment only, in the two dashboards:

1. **Cloudflare** — Zero Trust → Networks → Tunnels → `Proxmox-Server` → Add route → Published application:
   subdomain `sunset-vlog`, domain `abdoudiallo.fr`, service `http://10.10.10.7:80`.
2. **Nginx Proxy Manager** (`10.10.10.7:81`) — Proxy Host `sunset-vlog.abdoudiallo.fr` →
   `10.10.10.<LXC_ID>` port `4200`; in the **Advanced** tab add `client_max_body_size 0;` (NPM defaults to
   1 MB, which would reject even a 4 MiB chunk), then the SSL tab with Let's Encrypt + Force SSL.

Cloudflare caps a request at 100 MB, which is why the import page sends 4 MiB chunks and works for any clip
size. The admin bulk importer sends one request per batch, so use the LAN URL for batches that large.

If a local `.env` exists, `auto_deploy.sh` ships it; otherwise the first deploy generates
`/opt/sunset-vlog/.env` inside the LXC with a random administrator password and prints it (only used while
the account is created; change it later in **Admin → Settings**). Data lives in the `sunset-vlog-data`
Docker volume, so redeploys keep the library.

Everyday commands, inside the LXC (`pct enter <LXC_ID>`, then `cd /opt/sunset-vlog`):

| Task     | Command                                                              |
| -------- | -------------------------------------------------------------------- |
| Logs     | `docker compose -f docker-compose-prod.yml logs -f`                  |
| Restart  | `docker compose -f docker-compose-prod.yml restart`                  |
| Rollback | `TAG=<previous-tag> docker compose -f docker-compose-prod.yml up -d` |

`docker compose up -d --build` still runs the stack locally on <http://localhost:4200> (see below).

### Everyday commands

| Task                       | Command                                                           |
| -------------------------- | ----------------------------------------------------------------- |
| Start (build if needed)    | `docker compose up -d --build`                                    |
| Logs                       | `docker compose logs -f backend frontend`                         |
| Status / health            | `docker compose ps` (both containers become `healthy`)            |
| Stop (data kept)           | `docker compose down`                                             |
| Stop and wipe the library  | `docker compose down -v`                                          |
| Rebuild after code changes | `docker compose up -d --build`                                    |
| Rebuild one side only      | `docker compose build backend` or `docker compose build frontend` |

### Without Compose

Both images can be built and run independently. The frontend needs to resolve the backend by the name
`backend`, so put them on a shared user-defined network:

```bash
docker network create sunset-vlog

docker build -t sunset-vlog-backend:1.0.0 ./backend
docker build -t sunset-vlog-frontend:1.0.0 ./frontend

docker run -d --name sunset-vlog-backend --network sunset-vlog \
  -v sunset-vlog-data:/data \
  -e VLOG_ADMIN_PASSWORD=change-me \
  --restart unless-stopped \
  sunset-vlog-backend:1.0.0

docker run -d --name sunset-vlog-frontend --network sunset-vlog \
  -p 4200:8080 \
  --restart unless-stopped \
  sunset-vlog-frontend:1.0.0
```

The API is only reachable through the frontend proxy by default. To use curl or Swagger UI directly,
uncomment the `ports` block for `backend` in `docker-compose.yml` (or add `-p 8081:8080` to the `docker run`
above) and open <http://localhost:8081/api/docs>.

### Where the data lives

Everything stateful is under the backend's `/data` volume (`sunset-vlog-data`):

```
/data/
├── vlogdb.*            HSQLDB database files
├── videos/             originals, random file names
├── thumbs/             generated JPEG thumbnails
├── exports/            backup zips created from the admin UI (kept 48 h)
└── tmp/                multipart staging, resumable uploads (upload-sessions/), scratch files
```

Back it up either with the built-in exporter (**Admin → Backup → Create export archive**, recommended —
includes all metadata) or snapshot the volume:

```bash
docker run --rm -v sunset-vlog-data:/data -v "$PWD:/backup" alpine \
  tar czf /backup/sunset-vlog-backup.tgz -C /data .
```

Only **one backend container** may use a volume at a time (embedded database). Use a different port and
volume name for a second instance.

### Container details

- `backend/Dockerfile`: Maven/JDK 21 builds **and tests** the API, the runtime is an Alpine JRE 21 with
  ffmpeg/ffprobe. Runs as non-root `app` (UID 10001), health check on `/api/health`, 30 s graceful shutdown
  so the database closes cleanly.
- `frontend/Dockerfile`: Node 22 builds the UI, nginx 1.27 serves it. `frontend/nginx.conf` proxies
  `/api` and `/media` via Docker DNS (re-resolved every 10 s), strips the `Origin` header so the API is
  same-origin from the browser's point of view (works on `localhost`, a LAN IP or behind a TLS proxy),
  forwards Range requests, disables response buffering for video, disables request buffering for uploads and
  caps bodies at 4 GB. Static assets are cached; `index.html` is never cached. Health check on `/healthz`.
- If you bind-mount a host directory instead of the named volume, make it writable by UID 10001:
  `chown -R 10001:10001 /path/to/data` (or run the backend with `--user $(id -u):$(id -g)`).

## Uploading from an iPhone

The import page is built for phone use:

- **Tap the drop zone** to pick one or more videos from Photos (the whole area opens the native file
  picker, which is the only thing iOS Safari reliably allows).
- **Resumable, chunked uploads.** Each file is sent in 4 MiB chunks; the server appends them to a temporary
  file and reports how many bytes it has. If Safari is suspended when you lock the screen, the Wi-Fi drops,
  or the tab reloads, tapping **Import** again continues from the last confirmed chunk instead of restarting
  the whole transfer. The upload id is remembered in `localStorage` (keyed by file name and size), so this
  also works after a reload.
- **Per-chunk retries** (1.2 s / 3.5 s / 8 s backoff) and a two-minute stall watchdog: only the failed chunk
  is resent, never the whole file.
- The queue shows percentage, current speed and estimated time left; the screen is kept awake (Wake Lock)
  while a transfer runs, and leaving the page mid-upload triggers the browser's confirmation prompt.
- **Preview and rename each clip before uploading.** Every queued file gets a locally decoded thumbnail and
  its own title field; the placeholder is the video's date (read from the MP4/MOV metadata when available),
  so similar-looking clips are easy to tell apart.
- `.mov` / HEVC clips are accepted; ffprobe/ffmpeg extract duration, dimensions, rotation and a thumbnail.

**Use HTTPS.** Wake Lock only exists in a secure context, and iOS suspends uploads more readily on plain
HTTP. In production the Cloudflare tunnel and Nginx Proxy Manager terminate TLS — see
[Deploy it to the Proxmox LXC](#deploy-it-to-the-proxmox-lxc). A quick tunnel works too:

```bash
cloudflared tunnel --url http://localhost:4200
```

## Install it on the iPhone (app icon and widget)

The site is a website, so iOS cannot host a native widget for it directly, but it can be
installed as a full-screen web app and surfaced with a widget:

- **App icon (PWA)** — Safari → Share → **Add to Home Screen**. The manifest
  (`frontend/public/manifest.webmanifest`), the sun icons and the `apple-mobile-web-app-*`
  tags ship with the frontend; no service worker is used, so a deploy is never hidden behind
  a stale offline cache. The home-screen app has its own storage, so sign in once inside it.
- **Shortcuts widget** — a Shortcut with _URL_ + _Open URLs_ actions, added as a Shortcuts
  widget; tap to open the site.
- **Scriptable widget** — [`widgets/sunset-vlogs.js`](widgets/sunset-vlogs.js) shows the
  name, the vlog count (from the public `/api/health`) and online status; tapping opens the
  site.

Step-by-step instructions, including a native WidgetKit option:
[widgets/README.md](widgets/README.md).

## Sharing folders with guests

Folders → the **globe** button on a folder card → **Create public link**. The link
`https://<domain>/s/<token>` needs no account: guests get the folder header, a mosaic and a
full-screen vertical feed of that folder's vlogs. Only videos filed in that folder are
exposed — search, the rest of the library, the admin API and every write endpoint stay
behind the session. The feed is read-only; guests cannot like, edit, delete or upload.

- **Rotate** (`New link`) or **revoke** (`Stop sharing`) at any time: old page URLs, API
  responses _and_ direct media URLs stop working immediately.
- The token is 128 random bits, so the link is effectively a capability; treat it like a
  password and share it only with the people you want.
- Shared pages are marked `noindex`, and the guest endpoints expose only the folder's
  title, description, videos and their metadata.

## Features

### Library and discovery

- **Mosaic home** with a featured tile, hover previews, duration/views/tag overlays and per-clip watch progress.
- **Search** across titles, descriptions, tags and folders, with sorting by newest, oldest, title, length or views.
- **Infinite paging** and a **Continue watching** rail built from saved positions.
- **Favorites** plus **folder and tag chips** with counts and accent colours.
- **Edit anywhere**: title, description, tags, folder and favorite from the mosaic, player or admin.

### Playback

- **Vertical feed** with scroll-snap, one clip per screen, autoplay, a blurred poster backdrop and a tap-to-unmute cue.
- **Resume** from the last position, or start over; progress is saved per clip.
- **Action rail**: favorite, edit, download, copy link and move to trash.
- **Keyboard shortcuts**: `↓/j` next, `↑/k` previous, `Space` play/pause, `m` mute, `f` favorite, `e` edit, `Esc` back.
- **Deep links**: `/watch/:id`, and the feed URL tracks the current clip so a refresh or shared link reopens the same position.

### Importing

- **Drag & drop or browse**, multi-file queue with per-file status, progress, speed and ETA.
- **Per-clip titles**: every queued file has its own title field; the placeholder is the video date, and an empty field imports that date.
- **Local previews**: a frame is decoded in the browser for each queued file so you know which clip you are naming.
- **Capture date** from MP4/MOV metadata (`mvhd`), with file-modified date and filename as fallbacks.
- **Resumable 4 MiB chunked uploads**: per-chunk retries, stall watchdog, resume after a dropped connection or reload.
- **Server-side metadata** via ffmpeg/ffprobe: JPEG thumbnail, duration, width × height, rotation, MIME type and SHA-256.
- **Duplicate detection** by content hash; re-uploading a clip is skipped.
- **Batch tags and folder**, with inline folder creation.
- **Admin bulk importer** for large batches, with the same per-file thumbnails and titles.

### Sharing with guests

- Publish a folder from **Folders → globe** and copy its `/s/<token>` link.
- Guests see the folder header, mosaic and a full-screen vertical feed **without an account**.
- **Scoped and read-only**: only videos filed in that folder; search, other folders, the admin API and every write stay private.
- **Rotate** (`New link`) or **revoke** (`Stop sharing`) at any time; the old page, API and media URLs stop working immediately.
- Shared pages are `noindex`; guest views are counted. See [Sharing folders with guests](#sharing-folders-with-guests).

### Organizing and cleanup

- Folders with descriptions, accent colours, cover frames, counts and public-link state.
- Tags, favorites and a trash with restore, permanent delete and empty-all.
- Admin library table with search, multi-select bulk trash, favorite toggle and inline edit.

### Admin console

- **Dashboard**: totals, runtime, storage, views, favorites, top tag, folder breakdown and recent additions.
- **Library**: browse/search, multi-select, favorite, edit or trash clips.
- **Bulk import**: drop many files, get a thumbnail and editable title per file, and batch-apply tags/folder.
- **Backup**: export every video, thumbnail, folder, tag and watch position into one zip; import it on the same or a fresh instance.
- **Trash**: restore or delete permanently; empty in one click.
- **Maintenance**: rebuild thumbnails/metadata, purge expired upload sessions, orphan tags and stale temp files.
- **Settings**: active sessions list, password change and security overview.

### iPhone and PWA

- **Add to Home Screen** with manifest, sun icons and standalone display; no service worker, so a deploy is never hidden behind a stale cache.
- **Phone-first layout**: safe-area insets, `100dvh`, keyboard-aware viewport and 16 px form fields (no focus zoom on iOS).
- **Import from Photos**; HTTPS enables Wake Lock during long uploads and is required for reliable background transfers.
- Optional **Shortcuts** and **Scriptable** widgets — see [widgets/README.md](widgets/README.md).

### Security

- One administrator account; there is no public sign-up.
- Passwords hashed with **BCrypt (cost 12)**; never stored or logged in clear text.
- Sessions are 256-bit random bearer tokens; only their SHA-256 hashes are stored, with expiry.
- Five failed logins lock the account for two minutes; changing the password revokes every other session.
- Session-token media URLs keep the library private; shared folders use separate, revocable capability tokens.

## Screens

| Route        | What it does                                                                 |
| ------------ | ---------------------------------------------------------------------------- |
| `/login`     | Sign in; first-run password reminder                                         |
| `/`          | Mosaic with search, filters, favorites and Continue watching; opens the feed |
| `/watch/:id` | Deep-linked single-vlog view                                                 |
| `/import`    | Multi-file import with per-clip thumbnails, titles, tags and folder          |
| `/folders`   | Folder management, cover/count summary and public-link sharing               |
| `/admin`     | Dashboard, library, bulk import, backup, trash and settings                  |
| `/s/:token`  | Public read-only shared folder (no sign-in)                                  |

## Tech stack

| Layer     | Choice                                                                    |
| --------- | ------------------------------------------------------------------------- |
| Frontend  | Angular 20 (standalone components, signals, SCSS design system)           |
| Backend   | Java 21, Quarkus 3.33 (RESTEasy Reactive, Hibernate ORM Panache, Jackson) |
| Database  | HSQLDB 2.7 embedded file database (pure Java, no server to install)       |
| Passwords | BCrypt (`at.favre.lib:bcrypt`)                                            |
| Media     | ffmpeg / ffprobe (bundled in the image)                                   |
| API docs  | OpenAPI + Swagger UI at `/api/docs`                                       |

## Local development (without Docker)

Requirements: Java 21+, Maven 3.9+, Node.js 20.19+/22+, npm, and ffmpeg/ffprobe on `PATH` for thumbnails.

```bash
# terminal 1 — API on :8080
cd backend
mvn quarkus:dev

# terminal 2 — UI on :4200 (proxies /api and /media to :8080)
cd frontend
npm install
npm start
```

Open <http://localhost:4200>. Stop the Compose stack first if it is running — the Docker frontend publishes 4200 too. Data is written to `backend/data`.

## Configuration

Everything lives in `backend/src/main/resources/application.properties` and can be overridden with
environment variables (compose reads `.env`):

| Variable                        | Default                                 | Meaning                                              |
| ------------------------------- | --------------------------------------- | ---------------------------------------------------- |
| `VLOG_DATA_DIR`                 | `/data` (image) · `./data` (bare metal) | Root for DB, videos, thumbnails, temp files, exports |
| `VLOG_ADMIN_USERNAME`           | `admin`                                 | Bootstrap administrator name (first start only)      |
| `VLOG_ADMIN_PASSWORD`           | `changeme`                              | Bootstrap password (first start only)                |
| `VLOG_SESSION_TTL_HOURS`        | `336`                                   | Session lifetime (14 days)                           |
| `VLOG_FFMPEG_COMMAND`           | `ffmpeg`                                | ffmpeg executable                                    |
| `VLOG_FFPROBE_COMMAND`          | `ffprobe`                               | ffprobe executable                                   |
| `VLOG_IMPORT_MAX_FILE_SIZE`     | `4294967296`                            | Per-file import ceiling in bytes (4 GB)              |
| `VLOG_UPLOAD_CHUNK_SIZE_MB`     | `4`                                     | Chunk size the import page uploads with              |
| `VLOG_UPLOAD_MAX_CHUNK_MB`      | `32`                                    | Largest chunk body the API accepts                   |
| `VLOG_UPLOAD_SESSION_TTL_HOURS` | `24`                                    | How long an unfinished upload can be resumed         |
| `QUARKUS_HTTP_PORT`             | `8080`                                  | HTTP port                                            |
| `QUARKUS_HTTP_HOST`             | `0.0.0.0`                               | Bind address                                         |
| `JAVA_OPTS`                     | `-XX:MaxRAMPercentage=75.0`             | JVM flags used by the container entrypoint           |

## Backups

- **Recommended:** Admin → Backup → _Create export archive_. The zip contains `manifest.json`, every video and
  thumbnail, folders, tags and watch progress. Restore it on the same or a fresh instance; existing clips are
  matched by content hash and skipped.
- **Volume snapshot:** stop the container, then copy/tar `/data` (or use the `docker run --rm … tar` command
  above).

> The local workspace may already contain three generated demo clips under `backend/data`. They are **not**
> part of the image; a fresh Docker volume starts empty.

## API (prefix `/api`)

All endpoints require `Authorization: Bearer <token>` except `/api/auth/login`, `/api/health`
and `/api/public/**` (shared folders, scoped by the folder token). Media endpoints live under
`/media` and accept `?token=` for `<img>` / `<video>` tags.

| Method & path                                                    | Purpose                                                                  |
| ---------------------------------------------------------------- | ------------------------------------------------------------------------ |
| `POST /auth/login`                                               | Obtain a session token                                                   |
| `GET /auth/me` · `POST /auth/logout`                             | Session info / revoke                                                    |
| `POST /auth/password`                                            | Change password (revokes other sessions)                                 |
| `GET /videos`                                                    | Paged list: `q`, `folderId`, `tag`, `favorite`, `sort`, `page`, `size`   |
| `GET /videos/{id}`                                               | Single video                                                             |
| `PATCH /videos/{id}`                                             | Update title / description / tags / folder / favorite                    |
| `DELETE /videos/{id}`                                            | Soft delete (`?permanent=true` to purge)                                 |
| `POST /videos/{id}/restore`                                      | Restore from trash                                                       |
| `POST /videos/{id}/favorite`                                     | Toggle favorite                                                          |
| `POST /videos/{id}/view`                                         | Increment view counter                                                   |
| `PUT /videos/{id}/progress`                                      | Save watch position                                                      |
| `GET /videos/resume`                                             | Continue-watching entries                                                |
| `GET /videos/trash`                                              | Trashed videos                                                           |
| `POST /videos/import`                                            | Multipart upload (`files`, `title`, `tags`, `folderId`)                  |
| `POST /uploads`                                                  | Start a resumable upload (`fileName`, `sizeBytes`, `mimeType`)           |
| `GET /uploads/{id}`                                              | Bytes received so far and completion state                               |
| `PUT /uploads/{id}/chunks?offset=N`                              | Append one chunk (raw `application/octet-stream` body)                   |
| `POST /uploads/{id}/complete`                                    | Import the assembled file (`title`, `tags`, `folderId`)                  |
| `DELETE /uploads/{id}`                                           | Discard an unfinished upload                                             |
| `GET /folders`                                                   | Folders with counts and cover                                            |
| `POST /folders` · `PATCH /folders/{id}` · `DELETE /folders/{id}` | Folder CRUD                                                              |
| `POST /folders/{id}/share` · `DELETE /folders/{id}/share`        | Publish / revoke the folder's public link (`?rotate=true` for a new one) |
| `GET /public/folders/{token}`                                    | Public folder header + first page (no auth)                              |
| `GET /public/folders/{token}/videos`                             | Public page of that folder's videos (no auth)                            |
| `POST /public/folders/{token}/videos/{id}/view`                  | Count a guest view                                                       |
| `GET /media/share/{token}/{id}/stream` · `…/thumbnail`           | Guest media for a shared folder                                          |
| `GET /tags`                                                      | Tag cloud with counts                                                    |
| `GET /admin/stats`                                               | Dashboard metrics                                                        |
| `POST /admin/export`                                             | Build a backup zip                                                       |
| `POST /admin/import/archive`                                     | Restore a backup zip                                                     |
| `POST /admin/reindex`                                            | Rebuild thumbnails and media metadata                                    |
| `POST /admin/maintenance`                                        | Purge sessions, orphan tags, temp files                                  |
| `GET /admin/sessions`                                            | Active sessions                                                          |
| `GET /media/{id}/stream`                                         | Video with HTTP Range support                                            |
| `GET /media/{id}/thumbnail`                                      | JPEG thumbnail                                                           |
| `GET /media/{id}/download`                                       | Original file as attachment                                              |
| `GET /media/exports/{name}`                                      | Download a prepared backup zip                                           |

## Project layout

```
vlog-app/
├── backend/
│   ├── Dockerfile               API image (Maven build + ffmpeg runtime, tests)
│   ├── .dockerignore
│   └── src/
│       ├── main/java/app/vlog/
│       │   ├── config/          typed configuration
│       │   ├── dto/             API payloads + archive manifest
│       │   ├── entity/          Video, Folder, Tag, WatchProgress, sessions, credentials
│       │   ├── controller/      JAX-RS controllers
│       │   ├── service/         auth, storage/ffmpeg, imports, archives, stats
│       │   └── web/             auth filter, media routes, error mapping
│       └── test/                API/auth tests (in-memory HSQLDB)
├── frontend/
│   ├── Dockerfile               UI image (Node build + nginx)
│   ├── nginx.conf               SPA fallback + /api and /media reverse proxy
│   ├── ssr/                     unused Express/SSR draft (not part of the build)
│   ├── .dockerignore
│   └── src/app/
│       ├── core/                models, API client, auth, upload, previews, formatters
│       ├── pages/               login, home, folders, import, watch, shared, admin
│       └── shared/              icons, video card, editor dialog, hosts
├── docker-compose.yml           local stack (frontend + backend, builds locally)
├── auto_deploy.sh               build, ship and deploy to the LXC (fill LXC/Cloudflare config)
├── deploy_template/             generic deploy scripts, Quarkus/Spring Boot compose stacks, modular playbook
├── widgets/                     Scriptable widget + iPhone install notes
├── deploy/
│   ├── docker-compose-prod.yml  production stack (prebuilt images, port 4200, named volume)
│   ├── deploy-lxc.sh            runs on the Proxmox host (pct push + pct exec)
│   └── deploy-inside-lxc.sh     runs in the LXC (docker load, compose up, health gate)
├── .env.example                 bootstrap credentials / TZ for compose
├── scripts/                     optional Windows dev/build helpers
└── data/                        created at runtime for bare-metal runs
```

## Security notes

- This app is designed for a **single trusted user**. For internet exposure, terminate TLS (reverse proxy or
  tunnel) in front of the frontend container; the default bind is meant for LAN use.
- The backend container runs as UID 10001 with `no-new-privileges`. The database is embedded and protected by
  the filesystem; there are no DB credentials to leak.
- Media URLs contain the session token in the query string so native `<video>`/`<img>` elements work. Do not
  share those URLs; they remain valid until the session expires or is revoked.
- **Shared folder links are capabilities.** `/s/<token>` exposes only the videos filed in that folder,
  read-only; rotate or revoke the token from the Folders page to invalidate the page, the API and every media
  URL at once. Never publish the token anywhere you would not publish the folder's contents.
- Login rate limiting (5 attempts / 2 min lock) lives in the `admin_credentials` table.

## Troubleshooting

| Symptom                                               | Fix                                                                                                                                                                                                                                                                                                                |
| ----------------------------------------------------- | ------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------------ |
| `docker compose` says the engine is not running       | Start Docker Desktop (or your Docker daemon) and retry.                                                                                                                                                                                                                                                            |
| Port 4200 already in use                              | Change the frontend mapping in `docker-compose.yml`                                                                                                                                                                                                                                                                |
| `502 Bad Gateway` from the UI                         | The backend is starting or unhealthy: `docker compose ps`, `docker compose logs backend`. nginx re-resolves the backend name every 10 s.                                                                                                                                                                           |
| Login fails with `403 CORS Rejected - Invalid origin` | You are running an older frontend image. Rebuild it (`docker compose build frontend && docker compose up -d`): nginx now strips the `Origin` header for `/api` and `/media` because the UI and API share one origin. For direct API calls, add that origin to `quarkus.http.cors.origins` and rebuild the backend. |
| Container is `unhealthy`                              | Backend: `docker compose logs backend` (health check calls `/api/health`). Frontend: `docker compose logs frontend` (health check calls `/healthz`).                                                                                                                                                               |
| Uploads fail with 413                                 | Multipart imports: raise `quarkus.http.limits.max-body-size` (backend) and `client_max_body_size` in `frontend/nginx.conf`, then rebuild both images. Chunks: raise `VLOG_UPLOAD_MAX_CHUNK_MB` (default 32) or lower `VLOG_UPLOAD_CHUNK_SIZE_MB`.                                                                  |
| `ng build` fails on `src/server.ts` / `@angular/ssr`  | SSR was enabled in `angular.json` without its dependencies or `src/main.server.ts`, and the image serves a static bundle with nginx. Keep `build.options` free of `server`, `ssr` and `outputMode` (the draft is parked under `frontend/ssr/`).                                                                    |
| iPhone upload pauses when the screen locks            | Expected Safari behaviour. Keep the tab open; tapping **Import** again resumes from the last confirmed chunk. Deploy over HTTPS so Wake Lock can hold the screen on.                                                                                                                                               |
| Thumbnails missing                                    | The backend image includes ffmpeg; check `/api/health` reports `"ffmpeg": true`, then run _Admin → Backup → Rebuild thumbnails_.                                                                                                                                                                                   |
| Permission denied on a bind mount                     | Use the named volume, or `chown -R 10001:10001` the host directory.                                                                                                                                                                                                                                                |
| `Unable to acquire JDBC connection` / database lock   | Only one backend container may use a data volume. Stop the other one.                                                                                                                                                                                                                                              |
| Deep link returns 404 in dev                          | You opened a frontend URL without the dev server; use `npm start`. In the frontend container, deep links work through the nginx SPA fallback.                                                                                                                                                                      |
| Password no longer works after changing it            | Sessions are revoked on password change by design; sign in with the new password.                                                                                                                                                                                                                                  |
