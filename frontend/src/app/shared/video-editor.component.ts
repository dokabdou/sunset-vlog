import {
  ChangeDetectionStrategy,
  Component,
  OnInit,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ApiService } from '../core/api.service';
import { apiErrorMessage } from '../core/auth.interceptor';
import { FolderDto, VideoDto } from '../core/models';
import { ToastService } from '../core/toast.service';
import { IconComponent } from './icon.component';

@Component({
  selector: 'app-video-editor',
  standalone: true,
  imports: [FormsModule, IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './video-editor.component.html',
  styleUrl: './video-editor.component.scss',
})
export class VideoEditorComponent implements OnInit {
  readonly video = input.required<VideoDto>();
  readonly folders = input<FolderDto[]>([]);
  readonly saved = output<VideoDto>();
  readonly closed = output<void>();

  private readonly api = inject(ApiService);
  private readonly toast = inject(ToastService);

  readonly title = signal('');
  readonly description = signal('');
  readonly folderId = signal<number | null>(null);
  readonly tags = signal<string[]>([]);
  readonly tagDraft = signal('');
  readonly saving = signal(false);

  ngOnInit(): void {
    const video = this.video();
    this.title.set(video.title);
    this.description.set(video.description ?? '');
    this.folderId.set(video.folderId ?? null);
    this.tags.set([...video.tags]);
  }

  onFolderChange(value: string): void {
    this.folderId.set(value === '' ? null : Number(value));
  }

  addTagFromDraft(): void {
    const draft = this.tagDraft();
    const parts = draft
      .split(',')
      .map((part) => part.trim())
      .filter(Boolean);
    if (!parts.length) {
      this.tagDraft.set('');
      return;
    }
    const normalised = parts.map((part) =>
      part.replace(/^#+/, '').toLowerCase().replace(/\s+/g, '-').slice(0, 64),
    );
    this.tags.update((tags) => Array.from(new Set([...tags, ...normalised])));
    this.tagDraft.set('');
  }

  onTagKeydown(event: KeyboardEvent): void {
    if (event.key === 'Enter' || event.key === ',') {
      event.preventDefault();
      this.addTagFromDraft();
    } else if (event.key === 'Backspace' && !this.tagDraft()) {
      this.tags.update((tags) => tags.slice(0, -1));
    }
  }

  removeTag(tag: string): void {
    this.tags.update((tags) => tags.filter((value) => value !== tag));
  }

  save(): void {
    if (!this.title().trim()) {
      this.toast.error('A title is required.');
      return;
    }
    this.saving.set(true);
    this.api
      .updateVideo(this.video().id, {
        title: this.title().trim(),
        description: this.description().trim(),
        folderId: this.folderId(),
        tags: this.tags(),
      })
      .subscribe({
        next: (updated) => {
          this.saving.set(false);
          this.toast.success('Video updated.');
          this.saved.emit(updated);
        },
        error: (error) => {
          this.saving.set(false);
          this.toast.error(apiErrorMessage(error, 'Could not save the video.'));
        },
      });
  }

  close(): void {
    this.closed.emit();
  }

  onBackdrop(event: MouseEvent): void {
    if (event.target === event.currentTarget) this.close();
  }

  formatDuration(ms: number): string {
    if (!ms) return '—';
    const total = Math.round(ms / 1000);
    const minutes = Math.floor(total / 60);
    const seconds = total % 60;
    return `${minutes}:${seconds.toString().padStart(2, '0')}`;
  }

  formatBytes(bytes: number): string {
    if (!bytes) return '—';
    const units = ['B', 'KB', 'MB', 'GB'];
    let value = bytes;
    let unit = 0;
    while (value >= 1024 && unit < units.length - 1) {
      value /= 1024;
      unit++;
    }
    return `${value.toFixed(value < 10 && unit > 0 ? 1 : 0)} ${units[unit]}`;
  }

  dateLabel(iso: string): string {
    try {
      return new Date(iso).toLocaleDateString(undefined, {
        year: 'numeric',
        month: 'short',
        day: 'numeric',
      });
    } catch {
      return '';
    }
  }
}
