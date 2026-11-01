# Sunset Vlogs on the iPhone

The site is a website, so iOS will not turn it into a native widget by itself. You have
three practical levels, from zero-code to a real native widget:

| Option                       | What you get                                                                       | Effort                      |
| ---------------------------- | ---------------------------------------------------------------------------------- | --------------------------- |
| **Add to Home Screen (PWA)** | A real app icon (sunset sun) that opens the site full-screen without Safari chrome | 10 seconds                  |
| **Shortcuts widget**         | A tappable tile on the Home Screen that opens the site                             | 2 minutes                   |
| **Scriptable widget**        | A live widget: name, vlog count, online status; tap opens the site                 | 5 minutes                   |
| **Native WidgetKit app**     | A true iOS widget with whatever content you build                                  | Xcode + signing/sideloading |

The first two need nothing from this repo beyond the PWA manifest already in
`frontend/public/` — rebuild/redeploy the frontend once (`sh auto_deploy.sh --tag 1.0.1`)
so the manifest, icons and head tags ship.

> **Hostname:** the deploy config uses `sunset-vlog.abdoudiallo.fr` (singular). Use exactly
> the name that resolves in DNS; the widget script has a `SITE` constant to change if it is
> `sunset-vlogs.abdoudiallo.fr`.

## 1. Add it as an app icon (PWA)

1. Open the site in **Safari** (Chrome/Firefox on iOS cannot install web apps).
2. Share → **Add to Home Screen** → name it **Sunset** → **Add**.
3. It launches standalone with the sun icon. The login is per-app storage, so sign in once
   inside the home-screen app.

This uses `frontend/public/manifest.webmanifest` and the `apple-mobile-web-app-*` tags in
`index.html`; no service worker is installed, so there is no offline mode and no stale-cache
layer between you and a deploy.

## 2. Shortcuts widget (no third-party app)

1. **Shortcuts** → **+** → add **URL** with `https://sunset-vlog.abdoudiallo.fr`.
2. Add **Open URLs** and connect the URL action to it.
3. Name it **Sunset Vlogs**, pick an icon/colour, **Done**.
4. Home Screen → long press → **+** → **Shortcuts** → choose the medium widget → **Add**.
5. Long-press the widget → **Edit Widget** → **Shortcut** → **Sunset Vlogs**.

Tapping the tile runs the shortcut and opens the site in Safari.

## 3. Scriptable widget (live)

1. Install **Scriptable** (free, App Store).
2. Open Scriptable → **+** → paste [`sunset-vlogs.js`](sunset-vlogs.js) → name it
   **Sunset Vlogs** → **Done**.
3. Tap it once to preview the medium widget.
4. Home Screen → long press → **+** → **Scriptable** → medium → **Add**.
5. Long-press the widget → **Edit Widget**:
   - **Script**: `Sunset Vlogs`
   - **When Interacting**: **Open URL**
6. Tap the widget: Safari opens the site.

It shows `N vlogs` from `GET /api/health` (public, no token) and falls back to
"Private archive" when offline. Set `SHOW_LIVE_COUNT = false` at the top of the script for a
purely decorative widget, and change `SITE` if your hostname differs.

Limitations: the widget cannot log in, so it cannot show private thumbnails or the feed.
Showing the latest video would need a token-based read-only endpoint; ask if you want that.

## 4. Native WidgetKit app (optional)

A real widget (thumbnail of the latest vlog, deep link, interactive buttons) requires an app
with a Widget Extension:

1. Create an iOS App + Widget Extension in Xcode (SwiftUI `WidgetKit`), with an
   `AppIntent` or a `Link` that opens `https://sunset-vlog.abdoudiallo.fr`.
2. Sign it with a free Apple ID (the app expires after 7 days) or a paid developer account
   (1 year), and install via Xcode or AltStore/SideStore.
3. The widget process cannot embed the web app; it renders native views and can deep-link
   into Safari or an `SFSafariViewController`.

That is a separate iOS project; the web app needs no change for it.

## Why not just a "website widget"?

iOS Home Screen widgets are exclusively provided by apps and their Widget Extensions. A web
page cannot register a widget; the closest constructs are the PWA icon, the Shortcuts tile
and a Scriptable widget, which is what the options above use.
