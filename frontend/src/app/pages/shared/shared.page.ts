import {
  ChangeDetectionStrategy,
  Component,
  ElementRef,
  OnInit,
  inject,
  signal,
  viewChild,
} from '@angular/core';
import { Meta, Title } from '@angular/platform-browser';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { ApiService } from '../../core/api.service';
import { formatDate, formatDuration, formatTotalDuration } from '../../core/format';
import { PublicVideoDto, SharedFolderDto } from '../../core/models';
import { ToastService } from '../../core/toast.service';
import { IconComponent } from '../../shared/icon.component';

/**
 * Public, unauthenticated view of a folder its owner published at /s/<token>.
 *
 * It shows the folder header and a mosaic, plus a full-screen vertical feed
 * ("scroll through vlogs") that only contains videos from this folder. No
 * session, no search, no other folders: the share token scopes everything.
 */
@Component({
  selector: 'app-shared',
  standalone: true,
  imports: [RouterLink, IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './shared.page.html',
  styleUrl: './shared.page.scss',
})
export class SharedPage implements OnInit {
  readonly api = inject(ApiService);
  private readonly route = inject(ActivatedRoute);
  private readonly meta = inject(Meta);
  private readonly title = inject(Title);
  private readonly toast = inject(ToastService);

  readonly folder = signal<SharedFolderDto | null>(null);
  readonly videos = signal<PublicVideoDto[]>([]);
  readonly loading = signal(true);
  readonly loadingMore = signal(false);
  readonly hasMore = signal(false);
  readonly error = signal<'missing' | 'failed' | null>(null);
  /** Non-null while the immersive feed is open; also the current slide. */
  readonly feedIndex = signal<number | null>(null);
  /** Id of the video currently playing, if any. */
  readonly playingId = signal<number | null>(null);

  private token = '';
  private page = 0;
  private readonly viewed = new Set<number>();
  private readonly feedRef = viewChild<ElementRef<HTMLElement>>('feed');

  ngOnInit(): void {
    const token = this.route.snapshot.paramMap.get('token') ?? '';
    this.token = token;
    this.meta.addTag({ name: 'robots', content: 'noindex' });
    if (!/^[a-f0-9]{32}$/.test(token)) {
      this.loading.set(false);
      this.error.set('missing');
      return;
    }
    this.load();
  }

  load(): void {
    this.loading.set(true);
    this.error.set(null);
    this.page = 0;
    this.videos.set([]);
    this.api.publicFolder(this.token, 0, 24).subscribe({
      next: (folder) => {
        this.folder.set(folder);
        this.videos.set(folder.videos.items);
        this.page = folder.videos.page;
        this.hasMore.set(folder.videos.hasMore);
        this.loading.set(false);
        this.title.setTitle(`${folder.name} · Sunset Vlogs`);
      },
      error: (error) => {
        this.loading.set(false);
        this.error.set(error?.status === 404 ? 'missing' : 'failed');
      },
    });
  }

  loadMore(): void {
    if (!this.hasMore() || this.loadingMore() || this.error()) {
      return;
    }
    this.loadingMore.set(true);
    this.api.publicVideos(this.token, this.page + 1, 24).subscribe({
      next: (page) => {
        this.videos.update((videos) => [...videos, ...page.items]);
        this.page = page.page;
        this.hasMore.set(page.hasMore);
        this.loadingMore.set(false);
      },
      error: () => this.loadingMore.set(false),
    });
  }

  openFeed(index: number): void {
    this.feedIndex.set(index);
    this.playingId.set(null);
    this.countView(index);
    // The overlay is created by the @if, so wait for the next paint.
    setTimeout(() => {
      this.feedRef()
        ?.nativeElement.querySelectorAll<HTMLElement>('.feed-slide')
        .item(index)
        ?.scrollIntoView({ block: 'start' });
    });
  }

  closeFeed(): void {
    this.pauseAll();
    this.playingId.set(null);
    this.feedIndex.set(null);
  }

  onFeedScroll(): void {
    const feed = this.feedRef()?.nativeElement;
    if (!feed) {
      return;
    }
    const index = Math.round(feed.scrollTop / Math.max(feed.clientHeight, 1));
    if (this.feedIndex() !== index) {
      this.pauseAll();
      this.playingId.set(null);
      this.feedIndex.set(index);
      this.countView(index);
    }
    if (feed.scrollTop + feed.clientHeight > feed.scrollHeight - 900) {
      this.loadMore();
    }
  }

  /** Tap anywhere on the video: playing pauses, paused starts. */
  togglePlay(video: HTMLVideoElement): void {
    if (video.paused) {
      void video.play().catch(() => undefined);
    } else {
      video.pause();
    }
  }

  /** Only one video plays at a time. */
  onPlay(event: Event, id: number): void {
    const playing = event.target as HTMLVideoElement;
    this.playingId.set(id);
    this.feedRef()
      ?.nativeElement.querySelectorAll('video')
      .forEach((video) => {
        if (video !== playing) {
          video.pause();
        }
      });
  }

  onPause(id: number): void {
    if (this.playingId() === id) {
      this.playingId.set(null);
    }
  }

  private pauseAll(): void {
    this.feedRef()
      ?.nativeElement.querySelectorAll('video')
      .forEach((video) => video.pause());
  }

  async copyShareLink(): Promise<void> {
    try {
      await navigator.clipboard.writeText(window.location.href);
      this.toast.success('Public link copied.');
    } catch {
      this.toast.info('Copy the address from the browser bar.');
    }
  }

  duration(ms: number): string {
    return formatDuration(ms);
  }

  totalDuration(ms: number): string {
    return formatTotalDuration(ms);
  }

  date(iso: string): string {
    return formatDate(iso);
  }

  tagLine(tags: string[]): string {
    return tags
      .slice(0, 3)
      .map((tag) => `#${tag}`)
      .join(' ');
  }

  private countView(index: number): void {
    const video = this.videos()[index];
    if (!video || this.viewed.has(video.id)) {
      return;
    }
    this.viewed.add(video.id);
    this.api.recordPublicView(this.token, video.id).subscribe({ error: () => undefined });
  }
}
