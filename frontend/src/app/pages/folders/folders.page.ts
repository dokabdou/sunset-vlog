import { ChangeDetectionStrategy, Component, OnInit, inject, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { RouterLink } from '@angular/router';
import { ApiService } from '../../core/api.service';
import { apiErrorMessage } from '../../core/auth.interceptor';
import { ConfirmService } from '../../core/confirm.service';
import { FolderDto } from '../../core/models';
import { formatTotalDuration } from '../../core/format';
import { ToastService } from '../../core/toast.service';
import { IconComponent } from '../../shared/icon.component';

const SWATCHES = ['#ff7a29', '#ffb703', '#ff5d8f', '#63d29a', '#5da9ff', '#c084fc', '#f472b6'];

@Component({
  selector: 'app-folders',
  standalone: true,
  imports: [FormsModule, RouterLink, IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './folders.page.html',
  styleUrl: './folders.page.scss',
})
export class FoldersPage implements OnInit {
  readonly api = inject(ApiService);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);

  readonly swatches = SWATCHES;
  readonly folders = signal<FolderDto[]>([]);
  readonly loading = signal(true);
  readonly dialogOpen = signal(false);
  readonly editingId = signal<number | null>(null);
  readonly saving = signal(false);

  readonly shareTarget = signal<FolderDto | null>(null);
  readonly shareBusy = signal(false);

  readonly name = signal('');
  readonly description = signal('');
  readonly color = signal(SWATCHES[0]);

  readonly totalFolders = signal(0);
  readonly totalVideos = signal(0);

  ngOnInit(): void {
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.api.listFolders().subscribe({
      next: (folders) => {
        this.folders.set(folders);
        this.totalFolders.set(folders.length);
        this.totalVideos.set(folders.reduce((sum, folder) => sum + folder.videoCount, 0));
        this.loading.set(false);
      },
      error: (error) => {
        this.loading.set(false);
        this.toast.error(apiErrorMessage(error, 'Could not load folders.'));
      },
    });
  }

  openCreate(): void {
    this.editingId.set(null);
    this.name.set('');
    this.description.set('');
    this.color.set(SWATCHES[0]);
    this.dialogOpen.set(true);
  }

  openEdit(folder: FolderDto, event: Event): void {
    event.stopPropagation();
    event.preventDefault();
    this.editingId.set(folder.id);
    this.name.set(folder.name);
    this.description.set(folder.description ?? '');
    this.color.set(folder.color || SWATCHES[0]);
    this.dialogOpen.set(true);
  }

  save(): void {
    if (!this.name().trim()) {
      this.toast.error('Give the folder a name.');
      return;
    }
    this.saving.set(true);
    const id = this.editingId();
    const request = id
      ? this.api.updateFolder(id, {
          name: this.name().trim(),
          description: this.description().trim(),
          color: this.color(),
        })
      : this.api.createFolder(this.name().trim(), this.description().trim(), this.color());
    request.subscribe({
      next: () => {
        this.saving.set(false);
        this.dialogOpen.set(false);
        this.toast.success(id ? 'Folder updated.' : 'Folder created.');
        this.load();
      },
      error: (error) => {
        this.saving.set(false);
        this.toast.error(apiErrorMessage(error, 'Could not save the folder.'));
      },
    });
  }

  async remove(folder: FolderDto, event: Event): Promise<void> {
    event.stopPropagation();
    event.preventDefault();
    const confirmed = await this.confirm.ask({
      title: `Delete "${folder.name}"?`,
      message:
        folder.videoCount > 0
          ? `${folder.videoCount} vlogs are in this folder. They will stay in your library and simply become unfiled.`
          : 'This folder is empty and will be removed.',
      confirmLabel: 'Delete folder',
      danger: true,
    });
    if (!confirmed) return;
    this.api.deleteFolder(folder.id).subscribe({
      next: () => {
        this.toast.success('Folder deleted.');
        this.load();
      },
      error: (error) => this.toast.error(apiErrorMessage(error, 'Could not delete the folder.')),
    });
  }

  coverUrl(folder: FolderDto): string {
    return folder.coverVideoId ? this.api.signMedia(`/media/${folder.coverVideoId}/thumbnail`) : '';
  }

  // ------------------------------------------------------------------ sharing

  openShare(folder: FolderDto, event: Event): void {
    event.stopPropagation();
    event.preventDefault();
    this.shareTarget.set(folder);
  }

  closeShare(): void {
    this.shareTarget.set(null);
  }

  shareUrl(folder: FolderDto): string {
    return folder.shareToken ? `${window.location.origin}/s/${folder.shareToken}` : '';
  }

  selectAll(event: Event): void {
    (event.target as HTMLInputElement).select();
  }

  async copyShareLink(folder: FolderDto): Promise<void> {
    const url = this.shareUrl(folder);
    if (!url) return;
    try {
      await navigator.clipboard.writeText(url);
      this.toast.success('Public link copied.');
    } catch {
      this.toast.info('Select the link and copy it manually.');
    }
  }

  createShare(rotate = false): void {
    const folder = this.shareTarget();
    if (!folder || this.shareBusy()) return;
    this.shareBusy.set(true);
    this.api.shareFolder(folder.id, rotate).subscribe({
      next: (updated) => {
        this.shareBusy.set(false);
        this.replaceFolder(updated);
        this.shareTarget.set(updated);
        this.toast.success(rotate ? 'New public link created.' : 'Folder shared.');
      },
      error: (error) => {
        this.shareBusy.set(false);
        this.toast.error(apiErrorMessage(error, 'Could not share the folder.'));
      },
    });
  }

  stopShare(): void {
    const folder = this.shareTarget();
    if (!folder || this.shareBusy()) return;
    this.shareBusy.set(true);
    this.api.unshareFolder(folder.id).subscribe({
      next: (updated) => {
        this.shareBusy.set(false);
        this.replaceFolder(updated);
        this.shareTarget.set(updated);
        this.toast.success('Sharing stopped. The old link no longer works.');
      },
      error: (error) => {
        this.shareBusy.set(false);
        this.toast.error(apiErrorMessage(error, 'Could not stop sharing.'));
      },
    });
  }

  private replaceFolder(updated: FolderDto): void {
    this.folders.update((folders) =>
      folders.map((folder) => (folder.id === updated.id ? updated : folder)),
    );
  }

  closeDialog(): void {
    this.dialogOpen.set(false);
  }

  duration(ms: number): string {
    return formatTotalDuration(ms);
  }
}
