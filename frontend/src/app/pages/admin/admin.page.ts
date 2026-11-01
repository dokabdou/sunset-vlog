import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { HttpClient, HttpEventType } from '@angular/common/http';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { firstValueFrom } from 'rxjs';
import { ApiService } from '../../core/api.service';
import { apiErrorMessage } from '../../core/auth.interceptor';
import { AuthService } from '../../core/auth.service';
import { ConfirmService } from '../../core/confirm.service';
import { newId } from '../../core/ids';
import {
  ExportResultDto,
  FolderDto,
  ImportResultDto,
  SessionInfo,
  StatsDto,
  VideoDto,
} from '../../core/models';
import {
  formatBytes,
  formatDuration,
  formatTotalDuration,
  formatCount,
  formatDate,
} from '../../core/format';
import {
  createVideoThumbnail,
  defaultVlogTitle,
  forEachLimited,
  formatVlogDate,
  readVideoCreationDate,
} from '../../core/video-preview';
import { ToastService } from '../../core/toast.service';
import { IconComponent } from '../../shared/icon.component';
import { VideoEditorComponent } from '../../shared/video-editor.component';

type AdminTab = 'overview' | 'library' | 'bulk' | 'backup' | 'trash' | 'settings';

interface BulkItem {
  id: string;
  file: File;
  /** What the user typed; empty means "use defaultTitle". */
  title: string;
  /** Date-based suggestion, shown as the input placeholder. */
  defaultTitle: string;
  /** Data URL of a decoded frame; undefined while generating, null on failure. */
  thumbnail?: string | null;
  progress: number;
  status: 'pending' | 'uploading' | 'done' | 'error';
  message?: string;
}

@Component({
  selector: 'app-admin',
  standalone: true,
  imports: [FormsModule, RouterLink, IconComponent, VideoEditorComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './admin.page.html',
  styleUrl: './admin.page.scss',
})
export class AdminPage implements OnInit {
  readonly api = inject(ApiService);
  readonly auth = inject(AuthService);
  private readonly http = inject(HttpClient);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);
  private readonly route = inject(ActivatedRoute);

  readonly tabs: { id: AdminTab; label: string; icon: string }[] = [
    { id: 'overview', label: 'Overview', icon: 'layers' },
    { id: 'library', label: 'Library', icon: 'grid' },
    { id: 'bulk', label: 'Bulk import', icon: 'upload' },
    { id: 'backup', label: 'Backup', icon: 'download' },
    { id: 'trash', label: 'Trash', icon: 'trash' },
    { id: 'settings', label: 'Settings', icon: 'shield' },
  ];

  readonly tab = signal<AdminTab>('overview');
  readonly stats = signal<StatsDto | null>(null);
  readonly loadingStats = signal(true);
  readonly library = signal<VideoDto[]>([]);
  readonly loadingLibrary = signal(false);
  readonly search = signal('');
  readonly selection = signal<number[]>([]);
  readonly trash = signal<VideoDto[]>([]);
  readonly loadingTrash = signal(false);
  readonly folders = signal<FolderDto[]>([]);
  readonly editing = signal<VideoDto | null>(null);

  // bulk upload
  readonly bulkItems = signal<BulkItem[]>([]);
  readonly bulkTags = signal('');
  readonly bulkFolderId = signal<number | null>(null);
  readonly bulkFolderName = signal('');
  readonly bulkUploading = signal(false);

  // backup
  readonly exporting = signal(false);
  readonly exportResult = signal<ExportResultDto | null>(null);
  readonly importing = signal(false);
  readonly importResult = signal<ImportResultDto | null>(null);
  readonly reindexing = signal(false);
  readonly maintaining = signal(false);
  readonly sessions = signal<SessionInfo[]>([]);

  // settings
  readonly currentPassword = signal('');
  readonly newPassword = signal('');
  readonly confirmPassword = signal('');
  readonly changingPassword = signal(false);

  private searchTimer: ReturnType<typeof setTimeout> | null = null;

  readonly duration = formatDuration;
  readonly totalDuration = formatTotalDuration;
  readonly size = formatBytes;
  readonly views = formatCount;
  readonly date = formatDate;

  ngOnInit(): void {
    const requested = this.route.snapshot.queryParamMap.get('tab') as AdminTab | null;
    if (requested && this.tabs.some((item) => item.id === requested)) {
      this.tab.set(requested);
    }
    this.loadStats();
    this.loadFolders();
    this.loadSessions();
    if (this.tab() === 'library') this.loadLibrary();
    if (this.tab() === 'trash') this.loadTrash();
  }

  // ------------------------------------------------------------------ loads

  loadStats(): void {
    this.loadingStats.set(true);
    this.api.stats().subscribe({
      next: (stats) => {
        this.stats.set(stats);
        this.loadingStats.set(false);
      },
      error: (error) => {
        this.loadingStats.set(false);
        this.toast.error(apiErrorMessage(error, 'Could not load the dashboard.'));
      },
    });
  }

  loadFolders(): void {
    this.api
      .listFolders()
      .subscribe({ next: (folders) => this.folders.set(folders), error: () => undefined });
  }

  loadLibrary(): void {
    this.loadingLibrary.set(true);
    this.api
      .listVideos({ q: this.search().trim() || undefined, size: 200, sort: 'recent' })
      .subscribe({
        next: (page) => {
          this.library.set(page.items);
          this.loadingLibrary.set(false);
        },
        error: (error) => {
          this.loadingLibrary.set(false);
          this.toast.error(apiErrorMessage(error, 'Could not load the library.'));
        },
      });
  }

  loadTrash(): void {
    this.loadingTrash.set(true);
    this.api.listTrash().subscribe({
      next: (videos) => {
        this.trash.set(videos);
        this.loadingTrash.set(false);
      },
      error: (error) => {
        this.loadingTrash.set(false);
        this.toast.error(apiErrorMessage(error, 'Could not load the trash.'));
      },
    });
  }

  loadSessions(): void {
    this.api
      .sessions()
      .subscribe({ next: (sessions) => this.sessions.set(sessions), error: () => undefined });
  }

  switchTab(tab: AdminTab): void {
    this.tab.set(tab);
    if (tab === 'overview') this.loadStats();
    if (tab === 'library') this.loadLibrary();
    if (tab === 'trash') this.loadTrash();
    if (tab === 'backup') this.loadSessions();
  }

  onSearch(value: string): void {
    this.search.set(value);
    if (this.searchTimer) clearTimeout(this.searchTimer);
    this.searchTimer = setTimeout(() => this.loadLibrary(), 300);
  }

  // ---------------------------------------------------------------- library

  toggleSelect(id: number): void {
    this.selection.update((ids) =>
      ids.includes(id) ? ids.filter((value) => value !== id) : [...ids, id],
    );
  }

  isSelected(id: number): boolean {
    return this.selection().includes(id);
  }

  allSelected(): boolean {
    return this.library().length > 0 && this.library().every((video) => this.isSelected(video.id));
  }

  toggleAll(): void {
    this.selection.set(this.allSelected() ? [] : this.library().map((video) => video.id));
  }

  requestEdit(video: VideoDto): void {
    this.editing.set(video);
  }

  onSaved(updated: VideoDto): void {
    this.editing.set(null);
    this.library.update((videos) =>
      videos.map((video) => (video.id === updated.id ? updated : video)),
    );
    this.loadStats();
  }

  async trashSelected(): Promise<void> {
    const ids = this.selection();
    if (!ids.length) return;
    const confirmed = await this.confirm.ask({
      title: `Move ${ids.length} ${ids.length === 1 ? 'vlog' : 'vlogs'} to trash?`,
      message: 'They disappear from the mosaic and feed but can be restored from the trash tab.',
      confirmLabel: 'Move to trash',
      danger: true,
    });
    if (!confirmed) return;
    let moved = 0;
    for (const id of ids) {
      try {
        await firstValueFrom(this.api.deleteVideo(id));
        moved++;
      } catch {
        // continue with the rest
      }
    }
    this.selection.set([]);
    this.toast.success(`${moved} ${moved === 1 ? 'vlog' : 'vlogs'} moved to trash.`);
    this.loadLibrary();
    this.loadStats();
  }

  async trashOne(video: VideoDto): Promise<void> {
    const confirmed = await this.confirm.ask({
      title: 'Move to trash?',
      message: `"${video.title}" can be restored later from the trash tab.`,
      confirmLabel: 'Move to trash',
      danger: true,
    });
    if (!confirmed) return;
    this.api.deleteVideo(video.id).subscribe({
      next: () => {
        this.library.update((videos) => videos.filter((item) => item.id !== video.id));
        this.toast.success('Moved to trash.');
        this.loadStats();
      },
      error: (error) => this.toast.error(apiErrorMessage(error, 'Could not delete the video.')),
    });
  }

  async toggleFavorite(video: VideoDto): Promise<void> {
    try {
      const updated = await firstValueFrom(this.api.toggleFavorite(video.id));
      this.library.update((videos) =>
        videos.map((item) => (item.id === updated.id ? updated : item)),
      );
    } catch (error) {
      this.toast.error(apiErrorMessage(error, 'Could not update favorites.'));
    }
  }

  // -------------------------------------------------------------- bulk upload

  onBulkPicked(event: Event): void {
    const input = event.target as HTMLInputElement;
    if (input.files) this.addBulkFiles(Array.from(input.files));
    input.value = '';
  }

  onBulkDrop(event: DragEvent): void {
    event.preventDefault();
    const files = event.dataTransfer?.files;
    if (files?.length) this.addBulkFiles(Array.from(files));
  }

  addBulkFiles(files: File[]): void {
    const additions = files
      .filter(
        (file) =>
          file.type.startsWith('video/') || /\.(mp4|mov|webm|mkv|avi|m4v)$/i.test(file.name),
      )
      .map<BulkItem>((file) => ({
        id: newId(),
        file,
        title: '',
        defaultTitle: defaultVlogTitle(file),
        thumbnail: undefined,
        progress: 0,
        status: 'pending',
      }));
    if (!additions.length) {
      this.toast.error('Pick video files (mp4, mov, webm, mkv).');
      return;
    }
    this.bulkItems.update((items) => [...items, ...additions]);
    void forEachLimited(additions, 3, async (item) => {
      await this.refineBulkDate(item.id, item.file);
      await this.generateBulkThumbnail(item.id, item.file);
    });
  }

  setBulkTitle(id: string, title: string): void {
    this.patchBulk(id, { title });
  }

  /**
   * Best effort: read the capture date from the MP4/MOV header (`mvhd`) so the
   * placeholder is the real filming date rather than the export timestamp.
   */
  private async refineBulkDate(id: string, file: File): Promise<void> {
    const created = await readVideoCreationDate(file);
    if (!created) {
      return;
    }
    const current = this.bulkItems().find((item) => item.id === id);
    if (!current) {
      return;
    }
    this.patchBulk(id, { defaultTitle: formatVlogDate(created) });
  }

  private async generateBulkThumbnail(id: string, file: File): Promise<void> {
    const thumbnail = await createVideoThumbnail(file);
    // The item may have been removed while the frame was decoding.
    this.patchBulk(id, { thumbnail });
  }

  removeBulk(id: string): void {
    this.bulkItems.update((items) => items.filter((item) => item.id !== id));
  }

  async createBulkFolder(): Promise<void> {
    const name = this.bulkFolderName().trim();
    if (!name) return;
    try {
      const folder = await firstValueFrom(this.api.createFolder(name));
      this.folders.update((folders) => [...folders, folder]);
      this.bulkFolderId.set(folder.id);
      this.bulkFolderName.set('');
      this.toast.success(`Folder "${folder.name}" created.`);
    } catch (error) {
      this.toast.error(apiErrorMessage(error, 'Could not create the folder.'));
    }
  }

  async startBulkUpload(): Promise<void> {
    const queue = this.bulkItems().filter(
      (item) => item.status === 'pending' || item.status === 'error',
    );
    if (!queue.length || this.bulkUploading()) return;
    this.bulkUploading.set(true);
    let imported = 0;
    let failed = 0;

    for (const item of queue) {
      this.patchBulk(item.id, { status: 'uploading', progress: 0, message: undefined });
      try {
        const result = await this.uploadBulk(item);
        if (result.imported > 0) {
          imported++;
          this.patchBulk(item.id, { status: 'done', progress: 100, message: 'Imported' });
        } else {
          failed++;
          this.patchBulk(item.id, {
            status: 'error',
            progress: 100,
            message: result.errors[0] ?? 'Skipped',
          });
        }
      } catch (error) {
        failed++;
        this.patchBulk(item.id, {
          status: 'error',
          progress: 0,
          message: apiErrorMessage(error, 'Upload failed'),
        });
      }
    }

    this.bulkUploading.set(false);
    this.toast.success(`${imported} imported${failed ? `, ${failed} skipped/failed` : ''}.`);
    this.loadLibrary();
    this.loadStats();
    this.loadFolders();
  }

  private patchBulk(id: string, patch: Partial<BulkItem>): void {
    this.bulkItems.update((items) =>
      items.map((item) => (item.id === id ? { ...item, ...patch } : item)),
    );
  }

  private uploadBulk(item: BulkItem): Promise<ImportResultDto> {
    const current = this.bulkItems().find((entry) => entry.id === item.id) ?? item;
    const form = new FormData();
    form.append('files', current.file, current.file.name);
    form.append('title', current.title.trim() || current.defaultTitle);
    if (this.bulkTags().trim()) form.append('tags', this.bulkTags().trim());
    if (this.bulkFolderId() !== null) form.append('folderId', String(this.bulkFolderId()));

    return new Promise<ImportResultDto>((resolve, reject) => {
      this.http
        .post<ImportResultDto>('/api/videos/import', form, {
          reportProgress: true,
          observe: 'events',
        })
        .subscribe({
          next: (event) => {
            if (event.type === HttpEventType.UploadProgress && event.total) {
              this.patchBulk(item.id, { progress: Math.round((event.loaded / event.total) * 100) });
            }
            if (event.type === HttpEventType.Response && event.body) resolve(event.body);
          },
          error: (error) => reject(error),
        });
    });
  }

  // ------------------------------------------------------------------ backup

  exportArchive(): void {
    this.exporting.set(true);
    this.exportResult.set(null);
    this.api.exportArchive().subscribe({
      next: (result) => {
        this.exporting.set(false);
        this.exportResult.set(result);
        this.toast.success(`Archive ready: ${result.videoCount} vlogs.`);
      },
      error: (error) => {
        this.exporting.set(false);
        this.toast.error(apiErrorMessage(error, 'Export failed.'));
      },
    });
  }

  downloadExport(result: ExportResultDto): void {
    window.location.href = this.api.exportDownloadUrl(result);
  }

  onArchivePicked(event: Event): void {
    const input = event.target as HTMLInputElement;
    const file = input.files?.[0];
    input.value = '';
    if (!file) return;
    this.importing.set(true);
    this.importResult.set(null);
    this.api.importArchive(file).subscribe({
      next: (result) => {
        this.importing.set(false);
        this.importResult.set(result);
        this.toast.success(
          `${result.imported} vlogs restored${result.duplicates ? `, ${result.duplicates} duplicates skipped` : ''}.`,
        );
        this.loadStats();
        this.loadFolders();
        if (this.tab() === 'library') this.loadLibrary();
      },
      error: (error) => {
        this.importing.set(false);
        this.toast.error(apiErrorMessage(error, 'Import failed.'));
      },
    });
  }

  reindex(): void {
    this.reindexing.set(true);
    this.api.reindex().subscribe({
      next: (result) => {
        this.reindexing.set(false);
        this.toast.success(
          `Rebuilt ${result.thumbnails} thumbnails (${result.processed} videos scanned).`,
        );
        this.loadLibrary();
      },
      error: (error) => {
        this.reindexing.set(false);
        this.toast.error(apiErrorMessage(error, 'Reindex failed.'));
      },
    });
  }

  runMaintenance(): void {
    this.maintaining.set(true);
    this.api.maintenance().subscribe({
      next: (result) => {
        this.maintaining.set(false);
        const sessions = Number(result['expiredSessions'] ?? 0);
        const tags = Number(result['orphanTags'] ?? 0);
        this.toast.success(`Cleanup done Â· ${sessions} sessions, ${tags} tags removed.`);
        this.loadStats();
      },
      error: (error) => {
        this.maintaining.set(false);
        this.toast.error(apiErrorMessage(error, 'Maintenance failed.'));
      },
    });
  }

  // ------------------------------------------------------------------- trash

  restore(video: VideoDto): void {
    this.api.restoreVideo(video.id).subscribe({
      next: () => {
        this.trash.update((videos) => videos.filter((item) => item.id !== video.id));
        this.toast.success('Restored to the mosaic.');
        this.loadStats();
        this.loadLibrary();
      },
      error: (error) => this.toast.error(apiErrorMessage(error, 'Could not restore the video.')),
    });
  }

  async purge(video: VideoDto): Promise<void> {
    const confirmed = await this.confirm.ask({
      title: 'Delete permanently?',
      message: `"${video.title}" and its files are removed for good. This cannot be undone.`,
      confirmLabel: 'Delete forever',
      danger: true,
    });
    if (!confirmed) return;
    this.api.deleteVideo(video.id, true).subscribe({
      next: () => {
        this.trash.update((videos) => videos.filter((item) => item.id !== video.id));
        this.toast.success('Deleted permanently.');
        this.loadStats();
      },
      error: (error) => this.toast.error(apiErrorMessage(error, 'Could not delete the video.')),
    });
  }

  async emptyTrash(): Promise<void> {
    if (!this.trash().length) return;
    const confirmed = await this.confirm.ask({
      title: 'Empty the trash?',
      message: `${this.trash().length} videos will be permanently deleted, including their files.`,
      confirmLabel: 'Empty trash',
      danger: true,
    });
    if (!confirmed) return;
    this.api.emptyTrash().subscribe({
      next: (result) => {
        this.trash.set([]);
        this.toast.success(`${result.purged} videos permanently deleted.`);
        this.loadStats();
      },
      error: (error) => this.toast.error(apiErrorMessage(error, 'Could not empty the trash.')),
    });
  }

  // ---------------------------------------------------------------- settings

  changePassword(): void {
    const current = this.currentPassword();
    const next = this.newPassword();
    if (next.length < 8) {
      this.toast.error('The new password needs at least 8 characters.');
      return;
    }
    if (next !== this.confirmPassword()) {
      this.toast.error('The new passwords do not match.');
      return;
    }
    this.changingPassword.set(true);
    this.auth.changePassword(current, next).subscribe({
      next: () => {
        this.changingPassword.set(false);
        this.currentPassword.set('');
        this.newPassword.set('');
        this.confirmPassword.set('');
        this.toast.success('Password updated. Other sessions were signed out.');
        this.loadSessions();
      },
      error: (error) => {
        this.changingPassword.set(false);
        this.toast.error(apiErrorMessage(error, 'Could not change the password.'));
      },
    });
  }

  // ---------------------------------------------------------------- helpers

  maxFolderCount(): number {
    const stats = this.stats();
    if (!stats?.folderStats.length) return 1;
    return Math.max(...stats.folderStats.map((folder) => folder.videoCount), 1);
  }

  folderWidth(count: number): number {
    return Math.max(4, Math.round((count / this.maxFolderCount()) * 100));
  }

  selectionCount(): number {
    return this.selection().length;
  }

  thumb(video: VideoDto): string {
    return video.thumbnailUrl ? this.api.thumbnailUrl(video) : '';
  }

  bulkPending(): number {
    return this.bulkItems().filter((item) => item.status === 'pending' || item.status === 'error')
      .length;
  }

  bulkSize(): string {
    return formatBytes(this.bulkItems().reduce((sum, item) => sum + item.file.size, 0));
  }
}
