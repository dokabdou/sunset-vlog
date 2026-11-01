import { HttpClient, HttpErrorResponse, HttpEventType, HttpResponse } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import {
  TimeoutError,
  catchError,
  filter,
  firstValueFrom,
  map,
  take,
  tap,
  throwError,
  timeout,
} from 'rxjs';
import { ImportResultDto } from './models';

/** Server-side state of one resumable upload. */
export interface UploadStatus {
  uploadId: string;
  fileName: string;
  sizeBytes: number;
  receivedBytes: number;
  chunkSize: number;
  complete: boolean;
  createdAt: string;
}

export interface UploadOptions {
  title?: string;
  tags?: string[];
  folderId?: number | null;
}

export interface UploadProgress {
  sent: number;
  total: number;
  percent: number;
  bytesPerSecond: number;
  remainingSeconds: number | null;
}

type ProgressHandler = (progress: UploadProgress) => void;

const RESUME_PREFIX = 'sunset.upload.';
const MAX_ATTEMPTS = 4;
/** Waits between chunk retries: 1.2 s, 3.5 s, 8 s. */
const RETRY_DELAYS_MS = [1200, 3500, 8000];
/** No upload progress for this long means the phone lost the connection. */
const CHUNK_TIMEOUT_MS = 120_000;
/** Finalising hashes the file and runs ffmpeg, so allow it to take its time. */
const COMPLETE_TIMEOUT_MS = 600_000;
const PROGRESS_INTERVAL_MS = 150;
const FALLBACK_CHUNK_BYTES = 8 * 1024 * 1024;

/**
 * Uploads one file in small chunks with per-chunk retries and a resumable
 * session on the server.
 *
 * This is what makes importing from an iPhone practical: Safari suspends a tab
 * when the screen locks, mobile networks drop mid-transfer, and the usual
 * reverse proxies cap request bodies (Cloudflare: 100 MB). With chunking, a
 * failure only costs the chunk in flight - re-adding the same file resumes from
 * the last byte the server confirmed, even after a page reload.
 */
@Injectable({ providedIn: 'root' })
export class UploadService {
  private readonly http = inject(HttpClient);

  async upload(
    file: File,
    options: UploadOptions = {},
    onProgress?: ProgressHandler,
  ): Promise<ImportResultDto> {
    if (!file.size) {
      throw new Error('That file is empty.');
    }

    const key = resumeKey(file);
    let session = await this.openSession(file, key);
    const total = file.size;
    const chunkSize = session.chunkSize > 0 ? session.chunkSize : FALLBACK_CHUNK_BYTES;
    let sent = Math.min(session.receivedBytes, total);

    const startedAt = performance.now();
    const startSent = sent;
    let lastReport = 0;

    const report = (bytes: number, force = false): void => {
      const now = performance.now();
      if (!force && now - lastReport < PROGRESS_INTERVAL_MS) {
        return;
      }
      lastReport = now;
      const elapsed = (now - startedAt) / 1000;
      const moved = bytes - startSent;
      const speed = elapsed > 0.5 && moved > 0 ? moved / elapsed : 0;
      onProgress?.({
        sent: bytes,
        total,
        percent: total > 0 ? Math.min(100, Math.floor((bytes / total) * 100)) : 0,
        bytesPerSecond: speed,
        remainingSeconds: speed > 0 ? Math.max(1, Math.round((total - bytes) / speed)) : null,
      });
    };
    report(sent, true);

    let rewinds = 0;
    while (sent < total) {
      const previous = sent;
      const end = Math.min(sent + chunkSize, total);
      const chunk = file.slice(sent, end);
      const status = await this.putChunkWithRetry(session.uploadId, sent, chunk, (loaded) =>
        report(Math.min(total, sent + loaded)),
      );
      sent = Math.min(status.receivedBytes, total);
      if (sent < previous) {
        // The server lost (or compacted) some bytes; rewind and resend from there.
        if (++rewinds > 5) {
          throw new Error('The upload kept restarting. Please try again.');
        }
      } else if (sent === previous && sent < total) {
        throw new Error('The server did not accept the last chunk. Please try again.');
      }
      report(sent, true);
    }

    report(total, true);
    const result = await this.completeWithRetry(session.uploadId, options);
    clearResume(key);
    return result;
  }

  // ---------------------------------------------------------------- session

  /**
   * Reuses the upload id remembered for this exact file (same name and size)
   * when the server still has it, otherwise starts anew.
   */
  private async openSession(file: File, key: string): Promise<UploadStatus> {
    const saved = readResume(key);
    if (saved) {
      try {
        const status = await this.getStatus(saved);
        if (!status.complete && status.sizeBytes === file.size) {
          return status;
        }
      } catch {
        // Expired or discarded on the server - fall through to a fresh session.
      }
      clearResume(key);
    }
    const status = await this.start(file);
    writeResume(key, status.uploadId);
    return status;
  }

  private start(file: File): Promise<UploadStatus> {
    return firstValueFrom(
      this.http.post<UploadStatus>('/api/uploads', {
        fileName: file.name || 'video.mp4',
        sizeBytes: file.size,
        mimeType: file.type || null,
      }),
    );
  }

  private getStatus(uploadId: string): Promise<UploadStatus> {
    return firstValueFrom(this.http.get<UploadStatus>(`/api/uploads/${uploadId}`));
  }

  // ----------------------------------------------------------------- chunks

  private putChunkWithRetry(
    uploadId: string,
    offset: number,
    chunk: Blob,
    onLoaded: (loaded: number) => void,
  ): Promise<UploadStatus> {
    return this.withRetry(
      () => this.putChunk(uploadId, offset, chunk, onLoaded),
      // A conflict means the server has a different offset: ask for it and let
      // the caller continue from the confirmed byte count.
      () => this.getStatus(uploadId),
    );
  }

  private putChunk(
    uploadId: string,
    offset: number,
    chunk: Blob,
    onLoaded: (loaded: number) => void,
  ): Promise<UploadStatus> {
    const url = `/api/uploads/${uploadId}/chunks?offset=${offset}`;
    return firstValueFrom(
      this.http
        .put<UploadStatus>(url, chunk, {
          headers: { 'Content-Type': 'application/octet-stream' },
          reportProgress: true,
          observe: 'events',
        })
        .pipe(
          timeout({ each: CHUNK_TIMEOUT_MS }),
          catchError((error: unknown) =>
            throwError(() =>
              error instanceof TimeoutError
                ? new Error('The connection stalled. Tap Import again to resume.')
                : error,
            ),
          ),
          tap((event) => {
            if (event.type === HttpEventType.UploadProgress) {
              onLoaded(event.loaded);
            }
          }),
          filter(
            (event): event is HttpResponse<UploadStatus> => event.type === HttpEventType.Response,
          ),
          map((event) => event.body as UploadStatus),
          take(1),
        ),
    );
  }

  private completeWithRetry(uploadId: string, options: UploadOptions): Promise<ImportResultDto> {
    return this.withRetry(() => this.complete(uploadId, options));
  }

  private complete(uploadId: string, options: UploadOptions): Promise<ImportResultDto> {
    return firstValueFrom(
      this.http
        .post<ImportResultDto>(`/api/uploads/${uploadId}/complete`, {
          title: options.title || null,
          tags: options.tags ?? [],
          folderId: options.folderId ?? null,
        })
        .pipe(timeout({ first: COMPLETE_TIMEOUT_MS })),
    );
  }

  // ----------------------------------------------------------------- retries

  private async withRetry<T>(run: () => Promise<T>, recover?: () => Promise<T>): Promise<T> {
    let lastError: unknown;
    for (let index = 0; index < MAX_ATTEMPTS; index++) {
      try {
        return await run();
      } catch (error) {
        lastError = error;
        if (error instanceof HttpErrorResponse) {
          if (error.status === 409 && recover) {
            // The server has a different offset: take its number and continue.
            return await recover();
          }
          if (!isRetryable(error.status)) {
            throw error;
          }
        }
        if (index < MAX_ATTEMPTS - 1) {
          await delay(RETRY_DELAYS_MS[Math.min(index, RETRY_DELAYS_MS.length - 1)]);
        }
      }
    }
    throw lastError;
  }
}

/** Network blips and server hiccups are worth another attempt; 4xx are not. */
function isRetryable(status: number): boolean {
  return status === 0 || status === 408 || status === 425 || status === 429 || status >= 500;
}

function delay(ms: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, ms));
}

function resumeKey(file: File): string {
  // Name + size survives an iOS re-export of the same clip (its lastModified
  // can change on every pick), and the server verifies the size on resume.
  return `${RESUME_PREFIX}${file.name}|${file.size}`;
}

function readResume(key: string): string | null {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

function writeResume(key: string, uploadId: string): void {
  try {
    localStorage.setItem(key, uploadId);
  } catch {
    /* private mode or storage disabled - resume is a bonus, not a requirement */
  }
}

function clearResume(key: string): void {
  try {
    localStorage.removeItem(key);
  } catch {
    /* ignore */
  }
}

/** Exposed for tests and for the page's queue message. */
export function describeUploadProgress(progress: UploadProgress): string {
  if (progress.sent >= progress.total) {
    return 'Processing on the server…';
  }
  const parts: string[] = [];
  if (progress.bytesPerSecond > 0) {
    parts.push(`${formatRate(progress.bytesPerSecond)}/s`);
  }
  if (progress.remainingSeconds != null && progress.bytesPerSecond > 0) {
    parts.push(formatRemaining(progress.remainingSeconds));
  }
  return parts.join(' · ') || 'Uploading…';
}

function formatRate(bytesPerSecond: number): string {
  const units = ['B', 'KB', 'MB', 'GB'];
  let value = bytesPerSecond;
  let unit = 0;
  while (value >= 1024 && unit < units.length - 1) {
    value /= 1024;
    unit++;
  }
  return `${value.toFixed(value >= 100 || unit === 0 ? 0 : 1)} ${units[unit]}`;
}

function formatRemaining(seconds: number): string {
  if (seconds < 60) {
    return `~${seconds}s left`;
  }
  const minutes = Math.ceil(seconds / 60);
  return `~${minutes} min left`;
}
