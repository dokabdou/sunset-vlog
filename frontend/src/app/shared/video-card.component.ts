import {
  ChangeDetectionStrategy,
  Component,
  computed,
  inject,
  input,
  output,
  signal,
} from '@angular/core';
import { Router } from '@angular/router';
import { ApiService } from '../core/api.service';
import { VideoDto } from '../core/models';
import { formatCount, formatDuration } from '../core/format';
import { IconComponent } from './icon.component';

@Component({
  selector: 'app-video-card',
  standalone: true,
  imports: [IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './video-card.component.html',
  styleUrl: './video-card.component.scss',
})
export class VideoCardComponent {
  readonly video = input.required<VideoDto>();
  readonly feature = input(false);
  readonly feedQuery = input<Record<string, string | number | boolean | null>>({});

  readonly favoriteChanged = output<VideoDto>();
  readonly editRequested = output<VideoDto>();

  readonly api = inject(ApiService);
  private readonly router = inject(Router);

  readonly hovered = signal(false);
  readonly duration = computed(() => formatDuration(this.video().durationMs));
  readonly views = computed(() => formatCount(this.video().viewCount));
  readonly progress = computed(() => {
    const video = this.video();
    if (!video.resumePositionMs || !video.durationMs || video.completed) return 0;
    return Math.min(100, Math.round((video.resumePositionMs / video.durationMs) * 100));
  });

  private previewTimer: ReturnType<typeof setTimeout> | null = null;

  onEnter(): void {
    if (this.previewTimer) clearTimeout(this.previewTimer);
    this.previewTimer = setTimeout(() => this.hovered.set(true), 420);
  }

  onLeave(): void {
    if (this.previewTimer) clearTimeout(this.previewTimer);
    this.hovered.set(false);
  }

  open(): void {
    this.router.navigate(['/watch', this.video().id], { queryParams: this.feedQuery() });
  }

  toggleFavorite(event: Event): void {
    event.stopPropagation();
    this.api.toggleFavorite(this.video().id).subscribe({
      next: (updated) => this.favoriteChanged.emit(updated),
      error: () => undefined,
    });
  }

  requestEdit(event: Event): void {
    event.stopPropagation();
    this.editRequested.emit(this.video());
  }

  onPreviewError(): void {
    this.hovered.set(false);
  }
}
