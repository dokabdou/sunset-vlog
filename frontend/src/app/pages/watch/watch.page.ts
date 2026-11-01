import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  OnDestroy,
  OnInit,
  computed,
  inject,
  signal,
  viewChild,
  viewChildren,
} from '@angular/core';
import { ActivatedRoute, Router, RouterLink } from '@angular/router';
import { ApiService } from '../../core/api.service';
import { apiErrorMessage } from '../../core/auth.interceptor';
import { ConfirmService } from '../../core/confirm.service';
import { FolderDto, VideoDto } from '../../core/models';
import { formatCount, formatDuration, formatDate, timeAgo } from '../../core/format';
import { ToastService } from '../../core/toast.service';
import { IconComponent } from '../../shared/icon.component';
import { VideoEditorComponent } from '../../shared/video-editor.component';

@Component({
  selector: 'app-watch',
  standalone: true,
  imports: [RouterLink, IconComponent, VideoEditorComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './watch.page.html',
  styleUrl: './watch.page.scss',
})
export class WatchPage implements OnInit, OnDestroy {
  readonly api = inject(ApiService);
  private readonly route = inject(ActivatedRoute);
  private readonly router = inject(Router);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);

  readonly feed = viewChild<ElementRef<HTMLDivElement>>('feed');
  readonly stage = viewChild<ElementRef<HTMLDivElement>>('stage');
  readonly players = viewChildren<ElementRef<HTMLVideoElement>>('player');

  readonly videos = signal<VideoDto[]>([]);
  readonly folders = signal<FolderDto[]>([]);
  readonly index = signal(0);
  readonly loading = signal(true);
  readonly playing = signal(true);
  readonly muted = signal(true);
  readonly progressPercent = signal(0);
  readonly currentLabel = signal('0:00');
  readonly durationLabel = signal('0:00');
  readonly showResumeHint = signal(false);
  readonly editing = signal<VideoDto | null>(null);
  readonly filters = signal<Record<string, string | number | boolean | null>>({});

  readonly current = computed(() => this.videos()[this.index()] ?? null);
  readonly currentTitle = computed(() => this.current()?.title ?? 'Vertical feed');
  readonly filterSummary = computed(() => {
    const filter = this.filters();
    const parts: string[] = [];
    if (filter['folder']) {
      const folder = this.folders().find((item) => item.id === Number(filter['folder']));
      parts.push(folder ? folder.name : 'Folder');
    }
    if (filter['tag']) parts.push(`#${filter['tag']}`);
    if (filter['q']) parts.push(`“${filter['q']}”`);
    if (filter['favorite']) parts.push('Favorites');
    return parts;
  });

  private readonly viewed = new Set<number>();
  private readonly resumed = new Set<number>();
  private progressTimer: ReturnType<typeof setInterval> | null = null;
  private scrollFrame: number | null = null;

  readonly duration = formatDuration;
  readonly views = formatCount;
  readonly date = formatDate;
  readonly relative = timeAgo;

  ngOnInit(): void {
    const params = this.route.snapshot.queryParamMap;
    const filter: Record<string, string | number | boolean | null> = {};
    if (params.get('q')) filter['q'] = params.get('q');
    if (params.get('folder')) filter['folder'] = Number(params.get('folder'));
    if (params.get('tag')) filter['tag'] = params.get('tag');
    if (params.get('favorite')) filter['favorite'] = 1;
    if (params.get('sort')) filter['sort'] = params.get('sort');
    this.filters.set(filter);

    this.api
      .listFolders()
      .subscribe({ next: (folders) => this.folders.set(folders), error: () => undefined });
    this.load(Number(this.route.snapshot.paramMap.get('id')));

    this.progressTimer = setInterval(() => this.persistProgress(), 5000);
    document.addEventListener('keydown', this.onKeyDown);
  }

  ngOnDestroy(): void {
    if (this.progressTimer) clearInterval(this.progressTimer);
    document.removeEventListener('keydown', this.onKeyDown);
    this.persistProgress();
    this.players().forEach((ref) => ref.nativeElement.pause());
  }

  // ------------------------------------------------------------------ load

  private load(startId: number): void {
    this.loading.set(true);
    this.api
      .listVideos({
        q: (this.filters()['q'] as string) || undefined,
        folderId: (this.filters()['folder'] as number) || null,
        tag: (this.filters()['tag'] as string) || null,
        favorite: !!this.filters()['favorite'] || undefined,
        sort: (this.filters()['sort'] as string) || 'recent',
        page: 0,
        size: 100,
      })
      .subscribe({
        next: (result) => this.initialise(result.items, startId),
        error: (error) => {
          this.loading.set(false);
          this.toast.error(apiErrorMessage(error, 'Could not load the feed.'));
        },
      });
  }

  private initialise(items: VideoDto[], startId: number): void {
    const list = [...items];
    let startIndex = list.findIndex((video) => video.id === startId);
    if (startIndex < 0) {
      // The requested video is outside the current filter / page: load it on its own.
      this.api.getVideo(startId).subscribe({
        next: (video) => {
          list.unshift(video);
          this.applyList(list, 0);
        },
        error: () => this.applyList(list, 0),
      });
      return;
    }
    this.applyList(list, startIndex);
  }

  private applyList(list: VideoDto[], startIndex: number): void {
    this.videos.set(list);
    this.index.set(Math.max(0, startIndex));
    this.loading.set(false);
    this.syncUrl(list[Math.max(0, startIndex)]);
    setTimeout(() => {
      this.scrollToIndex(this.index(), false);
      this.activate(this.index());
    }, 40);
  }

  private scrollToIndex(index: number, smooth = true): void {
    const element = this.feed()?.nativeElement;
    if (!element) return;
    element.scrollTo({ top: index * element.clientHeight, behavior: smooth ? 'smooth' : 'auto' });
  }

  // --------------------------------------------------------------- playback

  private activate(index: number): void {
    const list = this.videos();
    const video = list[index];
    if (!video) return;
    const players = this.players();
    players.forEach((ref, i) => {
      if (i !== index) ref.nativeElement.pause();
    });
    const element = players[index]?.nativeElement;
    if (!element) return;
    element.muted = this.muted();
    const promise = element.play();
    if (promise && typeof promise.catch === 'function') {
      promise.catch(() => {
        element.muted = true;
        this.muted.set(true);
        element.play().catch(() => undefined);
      });
    }
    this.playing.set(true);
    if (!this.viewed.has(video.id)) {
      this.viewed.add(video.id);
      this.api.recordView(video.id).subscribe({
        next: () => {
          this.videos.update((items) =>
            items.map((item) =>
              item.id === video.id ? { ...item, viewCount: item.viewCount + 1 } : item,
            ),
          );
        },
        error: () => undefined,
      });
    }
  }

  onFeedScroll(): void {
    if (this.scrollFrame) return;
    this.scrollFrame = requestAnimationFrame(() => {
      this.scrollFrame = null;
      const element = this.feed()?.nativeElement;
      if (!element) return;
      const next = Math.round(element.scrollTop / Math.max(element.clientHeight, 1));
      const clamped = Math.min(Math.max(next, 0), this.videos().length - 1);
      if (clamped !== this.index()) this.goTo(clamped);
    });
  }

  goTo(index: number): void {
    if (index < 0 || index >= this.videos().length || index === this.index()) return;
    this.persistProgress();
    this.showResumeHint.set(false);
    this.progressPercent.set(0);
    this.currentLabel.set('0:00');
    this.index.set(index);
    this.scrollToIndex(index);
    this.activate(index);
    this.syncUrl(this.videos()[index]);
  }

  next(): void {
    this.goTo(this.index() + 1);
  }

  previous(): void {
    this.goTo(this.index() - 1);
  }

  togglePlay(): void {
    const element = this.activePlayer();
    if (!element) return;
    if (element.paused) {
      element.play().catch(() => undefined);
    } else {
      element.pause();
      this.persistProgress();
    }
  }

  onPlay(index: number): void {
    if (index === this.index()) this.playing.set(true);
  }

  onPause(index: number): void {
    if (index === this.index()) this.playing.set(false);
  }

  onEnded(index: number): void {
    if (index === this.index()) {
      this.playing.set(false);
      this.persistProgress();
      // Auto-advance to the next clip, like a vertical feed should.
      if (index < this.videos().length - 1) this.next();
    }
  }

  onLoadedMetadata(video: VideoDto, index: number, element: HTMLVideoElement): void {
    element.muted = this.muted();
    if (index !== this.index()) return;
    this.durationLabel.set(formatDuration(element.duration * 1000));
    if (
      video.resumePositionMs > 5000 &&
      !this.resumed.has(video.id) &&
      video.resumePositionMs < element.duration * 1000 - 3000
    ) {
      element.currentTime = video.resumePositionMs / 1000;
      this.resumed.add(video.id);
      this.showResumeHint.set(true);
    } else {
      this.resumed.add(video.id);
    }
  }

  onTimeUpdate(index: number, element: HTMLVideoElement): void {
    if (index !== this.index()) return;
    const duration = element.duration || 0;
    this.progressPercent.set(duration > 0 ? (element.currentTime / duration) * 100 : 0);
    this.currentLabel.set(formatDuration(element.currentTime * 1000));
    if (duration > 0) this.durationLabel.set(formatDuration(duration * 1000));
  }

  seek(event: MouseEvent, element: HTMLVideoElement): void {
    const target = event.currentTarget as HTMLElement;
    const rect = target.getBoundingClientRect();
    const ratio = Math.min(1, Math.max(0, (event.clientX - rect.left) / rect.width));
    if (element.duration > 0) {
      element.currentTime = ratio * element.duration;
      this.showResumeHint.set(false);
    }
  }

  startOver(): void {
    const element = this.activePlayer();
    if (!element) return;
    element.currentTime = 0;
    this.showResumeHint.set(false);
    element.play().catch(() => undefined);
  }

  toggleMute(): void {
    const next = !this.muted();
    this.muted.set(next);
    this.players().forEach((ref) => (ref.nativeElement.muted = next));
    if (!next)
      this.activePlayer()
        ?.play()
        .catch(() => undefined);
  }

  private activePlayer(): HTMLVideoElement | null {
    return this.players()[this.index()]?.nativeElement ?? null;
  }

  private persistProgress(): void {
    const video = this.current();
    const element = this.activePlayer();
    if (!video || !element || !element.duration || element.currentTime < 1) return;
    this.api
      .saveProgress(
        video.id,
        Math.round(element.currentTime * 1000),
        Math.round(element.duration * 1000),
      )
      .subscribe({ next: () => undefined, error: () => undefined });
  }

  // ---------------------------------------------------------------- actions

  toggleFavorite(): void {
    const video = this.current();
    if (!video) return;
    this.api.toggleFavorite(video.id).subscribe({
      next: (updated) => {
        this.videos.update((items) =>
          items.map((item) => (item.id === updated.id ? updated : item)),
        );
        this.toast.success(updated.favorite ? 'Added to favorites.' : 'Removed from favorites.');
      },
      error: (error) => this.toast.error(apiErrorMessage(error, 'Could not update favorites.')),
    });
  }

  copyLink(): void {
    const video = this.current();
    if (!video) return;
    const url = `${location.origin}/watch/${video.id}`;
    const write = navigator.clipboard?.writeText(url);
    if (!write) {
      this.toast.error('Clipboard access is not available in this browser.');
      return;
    }
    write.then(
      () => this.toast.success('Link copied to clipboard.'),
      () => this.toast.error('Could not copy the link.'),
    );
  }

  async moveToTrash(): Promise<void> {
    const video = this.current();
    if (!video) return;
    const confirmed = await this.confirm.ask({
      title: 'Move to trash?',
      message: `"${video.title}" goes to the trash and can be restored from the admin area.`,
      confirmLabel: 'Move to trash',
      danger: true,
    });
    if (!confirmed) return;
    this.api.deleteVideo(video.id).subscribe({
      next: () => {
        const remaining = this.videos().filter((item) => item.id !== video.id);
        this.videos.set(remaining);
        if (!remaining.length) {
          this.router.navigate(['/']);
          return;
        }
        this.index.set(Math.min(this.index(), remaining.length - 1));
        this.toast.success('Moved to trash.');
        this.scrollToIndex(this.index(), false);
        this.activate(this.index());
      },
      error: (error) => this.toast.error(apiErrorMessage(error, 'Could not delete the video.')),
    });
  }

  requestEdit(): void {
    const video = this.current();
    if (video) this.editing.set(video);
  }

  onSaved(updated: VideoDto): void {
    this.editing.set(null);
    this.videos.update((items) => items.map((item) => (item.id === updated.id ? updated : item)));
  }

  clearFilters(): void {
    const id = this.current()?.id ?? Number(this.route.snapshot.paramMap.get('id'));
    this.filters.set({});
    this.load(id);
  }

  enterFullscreen(): void {
    if (document.fullscreenElement) {
      document.exitFullscreen().catch(() => undefined);
      return;
    }
    const stage = this.stage()?.nativeElement;
    if (stage?.requestFullscreen) {
      stage.requestFullscreen().catch(() => undefined);
      return;
    }
    // iPhone Safari has no element fullscreen; use its native video player instead.
    const video = this.activePlayer() as
      (HTMLVideoElement & { webkitEnterFullscreen?: () => void }) | null;
    video?.webkitEnterFullscreen?.();
  }

  private syncUrl(video: VideoDto | undefined): void {
    if (!video) return;
    const query = new URLSearchParams();
    const filter = this.filters();
    if (filter['q']) query.set('q', String(filter['q']));
    if (filter['folder']) query.set('folder', String(filter['folder']));
    if (filter['tag']) query.set('tag', String(filter['tag']));
    if (filter['favorite']) query.set('favorite', '1');
    if (filter['sort']) query.set('sort', String(filter['sort']));
    const suffix = query.toString() ? `?${query.toString()}` : '';
    history.replaceState(null, '', `/watch/${video.id}${suffix}`);
  }

  // ------------------------------------------------------------- shortcuts

  private readonly onKeyDown = (event: KeyboardEvent): void => {
    const target = event.target as HTMLElement | null;
    if (
      target &&
      (target.tagName === 'INPUT' || target.tagName === 'TEXTAREA' || target.isContentEditable)
    ) {
      return;
    }
    switch (event.key) {
      case 'ArrowDown':
      case 'j':
      case 'J':
        event.preventDefault();
        this.next();
        break;
      case 'ArrowUp':
      case 'k':
      case 'K':
        event.preventDefault();
        this.previous();
        break;
      case ' ':
        event.preventDefault();
        this.togglePlay();
        break;
      case 'm':
      case 'M':
        this.toggleMute();
        break;
      case 'f':
      case 'F':
        this.toggleFavorite();
        break;
      case 'e':
      case 'E':
        this.requestEdit();
        break;
      case 'Escape':
        this.router.navigate(['/']);
        break;
    }
  };
}
