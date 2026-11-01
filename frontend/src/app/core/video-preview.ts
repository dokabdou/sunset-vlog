/**
 * Client-side helpers for previewing local video files before upload:
 * a frame for the queue thumbnail and the capture date for the default title.
 * Shared by the import page and the admin bulk importer.
 */

/** "Vlog · 18 Oct 2026, 20:58" from the file's modification date. */
export function defaultVlogTitle(file: File): string {
  const base = file.name
    .replace(/\.[^.]+$/, '')
    .replace(/[_-]+/g, ' ')
    .replace(/\s{2,}/g, ' ')
    .trim();
  if (file.lastModified) {
    return formatVlogDate(new Date(file.lastModified));
  }
  return base || 'Untitled vlog';
}

/**
 * Runs async per-file work with a small concurrency cap so dropping a large
 * batch does not decode dozens of videos at once.
 */
export async function forEachLimited<T>(
  items: readonly T[],
  limit: number,
  task: (item: T) => Promise<void>,
): Promise<void> {
  const queue = [...items];
  const worker = async (): Promise<void> => {
    for (let item = queue.shift(); item !== undefined; item = queue.shift()) {
      await task(item);
    }
  };
  const count = Math.max(1, Math.min(limit, queue.length));
  await Promise.all(Array.from({ length: count }, () => worker()));
}

export function formatVlogDate(date: Date): string {
  try {
    const label = new Intl.DateTimeFormat(undefined, {
      day: 'numeric',
      month: 'short',
      year: 'numeric',
      hour: '2-digit',
      minute: '2-digit',
    }).format(date);
    return `Vlog · ${label}`;
  } catch {
    return 'Vlog';
  }
}

/**
 * Reads `moov/mvhd` (ISO-BMFF / QuickTime) for the capture date. iPhone
 * exports often report "now" as the file modification time, so the container
 * metadata is the only reliable client-side source. Scans the first and last
 * MB of the file because `moov` can sit at either end.
 */
export async function readVideoCreationDate(file: File): Promise<Date | null> {
  const windowSize = 1024 * 1024;
  const slices: Blob[] = [file.slice(0, Math.min(file.size, windowSize))];
  if (file.size > windowSize) {
    slices.push(file.slice(Math.max(0, file.size - windowSize)));
  }
  for (const slice of slices) {
    try {
      const buffer = await slice.arrayBuffer();
      const date = findMvhdDate(new Uint8Array(buffer));
      if (date) {
        return date;
      }
    } catch {
      // unreadable slice: try the next one
    }
  }
  return null;
}

/**
 * Decodes a frame from the local file for the queue thumbnail.
 * Returns null when the browser cannot decode the codec (e.g. HEVC in Chrome).
 */
export function createVideoThumbnail(file: File): Promise<string | null> {
  return new Promise((resolve) => {
    let settled = false;
    const url = URL.createObjectURL(file);
    const video = document.createElement('video');

    const finish = (value: string | null): void => {
      if (settled) {
        return;
      }
      settled = true;
      window.clearTimeout(timer);
      video.onloadeddata = null;
      video.onseeked = null;
      video.onerror = null;
      video.removeAttribute('src');
      video.load();
      URL.revokeObjectURL(url);
      resolve(value);
    };

    const timer = window.setTimeout(() => finish(null), 12_000);

    const capture = (): void => {
      try {
        const width = 320;
        const ratio = video.videoHeight / video.videoWidth;
        if (!Number.isFinite(ratio) || ratio <= 0) {
          finish(null);
          return;
        }
        const canvas = document.createElement('canvas');
        canvas.width = width;
        canvas.height = Math.max(1, Math.round(width * ratio));
        const context = canvas.getContext('2d');
        if (!context) {
          finish(null);
          return;
        }
        context.drawImage(video, 0, 0, canvas.width, canvas.height);
        finish(canvas.toDataURL('image/jpeg', 0.72));
      } catch {
        finish(null);
      }
    };

    video.muted = true;
    video.playsInline = true;
    video.preload = 'auto';
    video.onerror = () => finish(null);
    video.onloadeddata = () => {
      try {
        const duration = Number.isFinite(video.duration) ? video.duration : 0;
        const target = duration > 1 ? Math.min(3, duration * 0.25) : 0;
        if (target <= 0) {
          capture();
          return;
        }
        video.onseeked = capture;
        video.currentTime = target;
      } catch {
        finish(null);
      }
    };
    video.src = url;
  });
}

function findMvhdDate(bytes: Uint8Array): Date | null {
  const view = new DataView(bytes.buffer, bytes.byteOffset, bytes.byteLength);
  for (let i = 4; i + 24 < bytes.length; i++) {
    // ASCII "mvhd"
    if (
      bytes[i] !== 0x6d ||
      bytes[i + 1] !== 0x76 ||
      bytes[i + 2] !== 0x68 ||
      bytes[i + 3] !== 0x64
    ) {
      continue;
    }
    const boxSize = view.getUint32(i - 4, false);
    if (boxSize < 90 || boxSize > 512) {
      continue;
    }
    const version = bytes[i + 4];
    if (version !== 0 && version !== 1) {
      continue;
    }
    const base = i + 8;
    try {
      let seconds: number;
      let timescale: number;
      if (version === 0) {
        if (base + 16 > bytes.length) {
          continue;
        }
        seconds = view.getUint32(base, false);
        timescale = view.getUint32(base + 8, false);
      } else {
        if (base + 24 > bytes.length) {
          continue;
        }
        const high = view.getUint32(base, false);
        const low = view.getUint32(base + 4, false);
        seconds = high * 2 ** 32 + low;
        timescale = view.getUint32(base + 16, false);
      }
      if (!seconds || !timescale) {
        continue;
      }
      const date = new Date(Date.UTC(1904, 0, 1) + seconds * 1000);
      const year = date.getUTCFullYear();
      if (year >= 1990 && year <= new Date().getUTCFullYear() + 1) {
        return date;
      }
    } catch {
      // malformed box: keep scanning
    }
  }
  return null;
}
