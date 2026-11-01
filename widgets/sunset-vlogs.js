// Sunset Vlogs — Scriptable widget
//
// A home-screen widget that shows the archive name, the vlog count and a
// status dot, and opens the site when tapped.
//
// Install: Scriptable (free, App Store) → + → paste this file → name it
// "Sunset Vlogs" → run once to preview → add a Scriptable widget to the Home
// Screen → long-press it → Edit Widget → Script: Sunset Vlogs,
// When Interacting: Open URL.

// The public site. If your DNS name is sunset-vlogs (with an s), change it here.
const SITE = "https://sunset-vlogs.abdoudiallo.fr";

// The widget reads /api/health, which is public and returns the vlog count.
// Set to false for a purely decorative widget (no network request).
const SHOW_LIVE_COUNT = true;

async function loadStats() {
  if (!SHOW_LIVE_COUNT) return null;
  try {
    const request = new Request(`${SITE}/api/health`);
    request.timeoutInterval = 6;
    request.headers = { Accept: "application/json" };
    const data = await request.loadJSON();
    if (data && data.status === "ok") {
      return { videos: Number(data.videos || 0) };
    }
  } catch (error) {
    // Offline or blocked: the widget falls back to a static look.
  }
  return null;
}

function buildWidget(stats) {
  const widget = new ListWidget();
  widget.url = SITE;
  widget.setPadding(14, 16, 14, 16);
  widget.refreshAfterDate = new Date(Date.now() + 15 * 60 * 1000);

  const gradient = new LinearGradient();
  gradient.colors = [new Color("#141420"), new Color("#08080a")];
  gradient.locations = [0, 1];
  gradient.startPoint = new Point(0.5, 0);
  gradient.endPoint = new Point(0.5, 1);
  widget.backgroundGradient = gradient;

  const header = widget.addStack();
  header.layoutHorizontally();
  header.centerAlignContent();

  const symbol = SFSymbol.named("sun.max.fill");
  symbol.applyFont(Font.systemFont(20));
  const sun = header.addImage(symbol.image);
  sun.tintColor = new Color("#ff8c42");
  sun.imageSize = new Size(22, 22);

  header.addSpacer(6);

  const title = header.addText("Sunset Vlogs");
  title.font = Font.boldSystemFont(16);
  title.textColor = Color.white();

  widget.addSpacer();

  if (stats) {
    const count = widget.addText(
      `${stats.videos} vlog${stats.videos === 1 ? "" : "s"}`,
    );
    count.font = Font.systemFont(13);
    count.textColor = new Color("#ffc15e");
  } else {
    const subtitle = widget.addText("Private archive");
    subtitle.font = Font.systemFont(12);
    subtitle.textColor = new Color("#ffc15e");
  }

  const hint = widget.addText(stats ? "online · tap to open" : "tap to open");
  hint.font = Font.systemFont(10);
  hint.textColor = new Color("#9a9aa5");

  return widget;
}

async function main() {
  const stats = await loadStats();
  const widget = buildWidget(stats);

  if (config.runsInWidget) {
    Script.setWidget(widget);
  } else {
    await widget.presentMedium();
  }
  Script.complete();
}

main().catch((error) => {
  console.error(error);
  Script.complete();
});
