import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  OnDestroy,
  OnInit,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { ApiService } from '../../core/api.service';
import { apiErrorMessage } from '../../core/auth.interceptor';
import { FolderDto, TagDto, VideoDto } from '../../core/models';
import { formatBytes, formatDuration } from '../../core/format';
import { newId } from '../../core/ids';
import { ToastService } from '../../core/toast.service';
import { UploadProgress, UploadService, describeUploadProgress } from '../../core/upload.service';
import {
  createVideoThumbnail,
  defaultVlogTitle,
  forEachLimited,
  formatVlogDate,
  readVideoCreationDate,
} from '../../core/video-preview';
import { IconComponent } from '../../shared/icon.component';

type UploadStatus = 'pending' | 'uploading' | 'done' | 'error';

/** Matches quarkus.http.limits.max-body-size / nginx client_max_body_size. */
const MAX_FILE_BYTES = 4 * 1024 * 1024 * 1024;
const VIDEO_FILE = /\.(mp4|m4v|mov|webm|mkv|avi|ogv|mpg|mpeg|wmv|flv|3gp|hevc|h265)$/i;

interface UploadItem {
  id: string;
  file: File;
  /** What the user typed; empty means "use defaultTitle". */
  title: string;
  /** Date-based suggestion, shown as the input placeholder. */
  defaultTitle: string;
  /** Data URL of a decoded frame; undefined while generating, null on failure. */
  thumbnail?: string | null;
  progress: number;
  status: UploadStatus;
  message?: string;
  video?: VideoDto;
}

interface WakeLockLike {
  release: () => Promise<void>;
  addEventListener?: (type: string, listener: () => void) => void;
}

interface WakeLockApi {
  request: (type: 'screen') => Promise<WakeLockLike>;
}

@Component({
  selector: 'app-import',
  standalone: true,
  imports: [FormsModule, RouterLink, IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './import.page.html',
  styleUrl: './import.page.scss',
})
export class ImportPage implements OnInit, OnDestroy {
  readonly api = inject(ApiService);
  private readonly uploader = inject(UploadService);
  private readonly toast = inject(ToastService);

  private readonly fileInput = viewChild<ElementRef<HTMLInputElement>>('fileInput');

  /** iPhone pauses uploads when the screen locks; only HTTPS can keep it awake. */
  readonly secureContext = window.isSecureContext;

  readonly items = signal<UploadItem[]>([]);
  readonly folders = signal<FolderDto[]>([]);
  readonly tags = signal<TagDto[]>([]);
  readonly recent = signal<VideoDto[]>([]);
  readonly dragging = signal(false);
  readonly uploading = signal(false);

  readonly tagsInput = signal('');
  readonly folderId = signal<number | null>(null);
  readonly newFolderName = signal('');
  readonly creatingFolder = signal(false);

  readonly formatSize = formatBytes;
  readonly formatDuration = formatDuration;

  private wakeLock: WakeLockLike | null = null;
  private readonly onVisibilityChange = (): void => {
    if (document.visibilityState === 'visible' && this.uploading()) {
      void this.requestWakeLock();
    }
  };
  /** A reload or closed tab would drop the queue; ask before losing it. */
  private readonly onBeforeUnload = (event: BeforeUnloadEvent): void => {
    if (!this.uploading()) {
      return;
    }
    event.preventDefault();
    event.returnValue = '';
  };

  ngOnInit(): void {
    this.loadFolders();
    this.loadTags();
    this.loadRecent();
    document.addEventListener('visibilitychange', this.onVisibilityChange);
    window.addEventListener('beforeunload', this.onBeforeUnload);
  }

  ngOnDestroy(): void {
    document.removeEventListener('visibilitychange', this.onVisibilityChange);
    window.removeEventListener('beforeunload', this.onBeforeUnload);
    this.releaseWakeLock();
  }

  // ------------------------------------------------------------------ files

  /** Opens the hidden file input from the dropzone or the "Add more" button. */
  openPicker(): void {
    this.fileInput()?.nativeElement.click();
  }

  onPicked(event: Event): void {
    const input = event.target as HTMLInputElement;
    if (input.files?.length) {
      this.addFiles(Array.from(input.files));
    }
    // Reset so picking the same file again still fires `change` (iOS keeps the value otherwise).
    input.value = '';
  }

  onDragOver(event: DragEvent): void {
    event.preventDefault();
    this.dragging.set(true);
  }

  onDragLeave(event: DragEvent): void {
    event.preventDefault();
    this.dragging.set(false);
  }

  onDrop(event: DragEvent): void {
    event.preventDefault();
    this.dragging.set(false);
    const files = event.dataTransfer?.files;
    if (files?.length) {
      this.addFiles(Array.from(files));
    }
  }

  addFiles(files: File[]): void {
    const existing = new Set(
      this.items().map((item) => `${item.file.name}:${item.file.size}:${item.file.lastModified}`),
    );
    const additions: UploadItem[] = [];
    let rejected = 0;
    let tooLarge = 0;

    for (const file of files) {
      if (!isVideoFile(file)) {
        rejected++;
        continue;
      }
      if (file.size > MAX_FILE_BYTES) {
        tooLarge++;
        continue;
      }
      const key = `${file.name}:${file.size}:${file.lastModified}`;
      if (existing.has(key)) {
        continue;
      }
      existing.add(key);
      additions.push({
        id: newId(),
        file,
        title: '',
        defaultTitle: defaultVlogTitle(file),
        thumbnail: undefined,
        progress: 0,
        status: 'pending',
      });
    }

    if (rejected) {
      this.toast.error(
        `${rejected} file${rejected === 1 ? ' is' : 's are'} not a video and ${rejected === 1 ? 'was' : 'were'} skipped.`,
      );
    }
    if (tooLarge) {
      this.toast.error(
        `${tooLarge} file${tooLarge === 1 ? ' is' : 's are'} larger than the 4 GB limit.`,
      );
    }
    if (!additions.length) {
      if (!rejected && !tooLarge) {
        this.toast.info('Those files are already in the queue.');
      }
      return;
    }

    this.items.update((items) => [...items, ...additions]);
    void forEachLimited(additions, 3, async (item) => {
      await this.refineDate(item.id, item.file);
      await this.makeThumbnail(item.id, item.file);
    });
  }

  setItemTitle(id: string, title: string): void {
    this.updateItem(id, { title });
  }

  /**
   * Best effort: read the capture date from the MP4/MOV header (`mvhd`) so the
   * placeholder is the real filming date rather than the export timestamp.
   */
  private async refineDate(id: string, file: File): Promise<void> {
    const created = await readVideoCreationDate(file);
    if (!created) {
      return;
    }
    if (!this.items().some((item) => item.id === id)) {
      return;
    }
    this.updateItem(id, { defaultTitle: formatVlogDate(created) });
  }

  private async makeThumbnail(id: string, file: File): Promise<void> {
    const thumbnail = await createVideoThumbnail(file);
    this.updateItem(id, { thumbnail });
  }

  removeItem(item: UploadItem, event?: Event): void {
    event?.stopPropagation();
    this.items.update((items) => items.filter((entry) => entry.id !== item.id));
  }

  clearFinished(): void {
    this.items.update((items) =>
      items.filter((item) => item.status !== 'done' && item.status !== 'error'),
    );
  }

  private updateItem(id: string, patch: Partial<UploadItem>): void {
    this.items.update((items) =>
      items.map((item) => (item.id === id ? { ...item, ...patch } : item)),
    );
  }

  // ---------------------------------------------------------------- uploads

  async startUpload(): Promise<void> {
    const queue = this.items().filter(
      (item) => item.status === 'pending' || item.status === 'error',
    );
    if (!queue.length || this.uploading()) {
      return;
    }
    const tags = this.tagsInput()
      .split(',')
      .map((tag) => tag.trim())
      .filter(Boolean);
    const folderId = this.folderId();
    let imported = 0;
    let duplicates = 0;
    let failed = 0;

    this.uploading.set(true);
    void this.requestWakeLock();
    try {
      for (const item of queue) {
        this.updateItem(item.id, {
          status: 'uploading',
          progress: 0,
          message: 'Starting…',
        });
        try {
          // Read the latest title so edits made while earlier files upload still apply.
          const current = this.items().find((entry) => entry.id === item.id) ?? item;
          const title = current.title.trim() || current.defaultTitle;
          const result = await this.uploader.upload(
            item.file,
            { title, tags, folderId },
            (progress) => this.onUploadProgress(item.id, progress),
          );
          if (result.imported > 0) {
            imported++;
            this.updateItem(item.id, {
              status: 'done',
              progress: 100,
              message: undefined,
              title,
              video: result.videos[0],
            });
          } else if (result.duplicates > 0) {
            // A retried upload can land twice; the server dedupes by hash, so this is success.
            duplicates++;
            this.updateItem(item.id, {
              status: 'done',
              progress: 100,
              message: result.errors[0] ?? 'Already in your library',
            });
          } else {
            failed++;
            this.updateItem(item.id, {
              status: 'error',
              progress: 100,
              message: result.errors[0] ?? 'Upload failed',
            });
          }
        } catch (error) {
          failed++;
          this.updateItem(item.id, {
            status: 'error',
            progress: 0,
            message: apiErrorMessage(error, 'Upload failed'),
          });
        }
      }
    } finally {
      this.uploading.set(false);
      this.releaseWakeLock();
      this.loadRecent();
      this.loadTags();
      this.loadFolders();

      if (imported) {
        this.toast.success(`${imported} ${imported === 1 ? 'vlog' : 'vlogs'} imported.`);
      }
      if (duplicates) {
        this.toast.info(
          `${duplicates} skipped because ${duplicates === 1 ? 'it is' : 'they are'} already in the library.`,
        );
      }
      if (failed) {
        this.toast.error(
          `${failed} ${failed === 1 ? 'file' : 'files'} could not be imported. Tap Import again to resume.`,
        );
      }
    }
  }

  private onUploadProgress(id: string, progress: UploadProgress): void {
    this.updateItem(id, {
      status: 'uploading',
      progress: progress.percent,
      message: describeUploadProgress(progress),
    });
  }

  // ------------------------------------------------------------- wake lock

  /**
   * Phones pause background uploads; keeping the screen awake while a transfer
   * runs makes big iPhone clips much more reliable. Silently ignored where the
   * API is unavailable (it also requires HTTPS).
   */
  private async requestWakeLock(): Promise<void> {
    if (this.wakeLock) {
      return;
    }
    try {
      const wakeLock = (navigator as unknown as { wakeLock?: WakeLockApi }).wakeLock;
      if (!wakeLock?.request) {
        return;
      }
      const lock = await wakeLock.request('screen');
      this.wakeLock = lock;
      lock.addEventListener?.('release', () => {
        this.wakeLock = null;
      });
    } catch {
      this.wakeLock = null;
    }
  }

  private releaseWakeLock(): void {
    const lock = this.wakeLock;
    this.wakeLock = null;
    if (lock) {
      lock.release().catch(() => undefined);
    }
  }

  // ---------------------------------------------------------------- folders

  private loadFolders(): void {
    this.api
      .listFolders()
      .subscribe({ next: (folders) => this.folders.set(folders), error: () => undefined });
  }

  private loadTags(): void {
    this.api
      .listTags()
      .subscribe({ next: (tags) => this.tags.set(tags.slice(0, 12)), error: () => undefined });
  }

  private loadRecent(): void {
    this.api.listVideos({ size: 6, sort: 'recent' }).subscribe({
      next: (page) => this.recent.set(page.items),
      error: () => undefined,
    });
  }

  selectFolder(value: string): void {
    this.folderId.set(value === '' ? null : Number(value));
  }

  async createFolder(): Promise<void> {
    const name = this.newFolderName().trim();
    if (!name) {
      return;
    }
    this.creatingFolder.set(true);
    try {
      const folder = await firstValueFrom(this.api.createFolder(name));
      this.folders.update((folders) => [...folders, folder]);
      this.folderId.set(folder.id);
      this.newFolderName.set('');
      this.toast.success(`Folder "${folder.name}" created.`);
    } catch (error) {
      this.toast.error(apiErrorMessage(error, 'Could not create the folder.'));
    } finally {
      this.creatingFolder.set(false);
    }
  }

  appendTag(tag: string): void {
    const current = this.tagsInput()
      .split(',')
      .map((value) => value.trim())
      .filter(Boolean);
    if (!current.includes(tag)) {
      current.push(tag);
    }
    this.tagsInput.set(current.join(', '));
  }

  // ---------------------------------------------------------------- display

  pendingCount(): number {
    return this.items().filter((item) => item.status === 'pending' || item.status === 'error')
      .length;
  }

  doneCount(): number {
    return this.items().filter((item) => item.status === 'done').length;
  }

  totalSize(): string {
    return formatBytes(this.items().reduce((sum, item) => sum + item.file.size, 0));
  }

  thumb(video: VideoDto): string {
    return video.thumbnailUrl ? this.api.thumbnailUrl(video) : '';
  }

  watchLink(video: VideoDto): string {
    return `/watch/${video.id}`;
  }

  trackItem(_: number, item: UploadItem): string {
    return item.id;
  }
}

function isVideoFile(file: File): boolean {
  return file.type.startsWith('video/') || VIDEO_FILE.test(file.name);
}
