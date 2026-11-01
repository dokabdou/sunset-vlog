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
} from '@angular/core';
import { FormsModule } from '@angular/forms';
import { ActivatedRoute, ParamMap, Router, RouterLink } from '@angular/router';
import { ApiService } from '../../core/api.service';
import { apiErrorMessage } from '../../core/auth.interceptor';
import { FolderDto, ResumeEntry, SortKey, TagDto, VideoDto } from '../../core/models';
import { formatCount, formatDuration, formatTotalDuration, timeAgo } from '../../core/format';
import { ToastService } from '../../core/toast.service';
import { ConfirmService } from '../../core/confirm.service';
import { IconComponent } from '../../shared/icon.component';
import { VideoCardComponent } from '../../shared/video-card.component';
import { VideoEditorComponent } from '../../shared/video-editor.component';

const PAGE_SIZE = 24;

@Component({
  selector: 'app-home',
  standalone: true,
  imports: [RouterLink, FormsModule, IconComponent, VideoCardComponent, VideoEditorComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  templateUrl: './home.page.html',
  styleUrl: './home.page.scss',
})
export class HomePage implements OnInit, OnDestroy {
  readonly api = inject(ApiService);
  private readonly router = inject(Router);
  private readonly route = inject(ActivatedRoute);
  private readonly toast = inject(ToastService);
  private readonly confirm = inject(ConfirmService);

  readonly searchInput = viewChild<ElementRef<HTMLInputElement>>('searchInput');

  readonly videos = signal<VideoDto[]>([]);
  readonly folders = signal<FolderDto[]>([]);
  readonly tags = signal<TagDto[]>([]);
  readonly resume = signal<ResumeEntry[]>([]);
  readonly loading = signal(true);
  readonly loadingMore = signal(false);
  readonly total = signal(0);
  readonly hasMore = signal(false);
  readonly page = signal(0);
  readonly editing = signal<VideoDto | null>(null);

  readonly q = signal('');
  readonly folderId = signal<number | null>(null);
  readonly tag = signal<string | null>(null);
  readonly favoritesOnly = signal(false);
  readonly sort = signal<SortKey>('recent');

  readonly activeFolder = computed(
    () => this.folders().find((folder) => folder.id === this.folderId()) ?? null,
  );
  readonly filtersActive = computed(
    () =>
      !!this.q().trim() || this.folderId() !== null || this.tag() !== null || this.favoritesOnly(),
  );
  readonly hero = computed(() => (this.filtersActive() ? null : (this.videos()[0] ?? null)));
  readonly topTags = computed(() => this.tags().slice(0, 16));
  readonly feedQuery = computed<Record<string, string | number | boolean | null>>(() => {
    const query: Record<string, string | number | boolean | null> = {};
    if (this.q().trim()) query['q'] = this.q().trim();
    if (this.folderId() !== null) query['folder'] = this.folderId();
    if (this.tag()) query['tag'] = this.tag();
    if (this.favoritesOnly()) query['favorite'] = 1;
    if (this.sort() !== 'recent') query['sort'] = this.sort();
    return query;
  });
  readonly totalRuntime = computed(() =>
    formatTotalDuration(this.videos().reduce((sum, video) => sum + (video.durationMs || 0), 0)),
  );

  private searchTimer: ReturnType<typeof setTimeout> | null = null;
  private readonly onKeyDown = (event: KeyboardEvent): void => this.handleShortcut(event);

  ngOnInit(): void {
    this.loadFolders();
    this.loadTags();
    this.loadResume();
    document.addEventListener('keydown', this.onKeyDown);

    this.route.queryParamMap.subscribe((params) => {
      this.applyParams(params);
      this.reload();
    });
  }

  ngOnDestroy(): void {
    document.removeEventListener('keydown', this.onKeyDown);
    if (this.searchTimer) clearTimeout(this.searchTimer);
  }

  // ------------------------------------------------------------- data load

  private applyParams(params: ParamMap): void {
    this.q.set(params.get('q') ?? '');
    const folder = params.get('folder');
    this.folderId.set(folder ? Number(folder) : null);
    this.tag.set(params.get('tag'));
    this.favoritesOnly.set(params.get('favorite') === '1');
    const sort = params.get('sort') as SortKey | null;
    this.sort.set(
      sort && ['recent', 'oldest', 'title', 'duration', 'shortest', 'views'].includes(sort)
        ? sort
        : 'recent',
    );
  }

  reload(): void {
    this.loading.set(true);
    this.page.set(0);
    this.api
      .listVideos({
        q: this.q().trim() || undefined,
        folderId: this.folderId(),
        tag: this.tag(),
        favorite: this.favoritesOnly() || undefined,
        sort: this.sort(),
        page: 0,
        size: PAGE_SIZE,
      })
      .subscribe({
        next: (result) => {
          this.videos.set(result.items);
          this.total.set(result.total);
          this.hasMore.set(result.hasMore);
          this.loading.set(false);
        },
        error: (error) => {
          this.loading.set(false);
          this.toast.error(apiErrorMessage(error, 'Could not load your vlogs.'));
        },
      });
  }

  loadMore(): void {
    if (!this.hasMore() || this.loadingMore()) return;
    const nextPage = this.page() + 1;
    this.loadingMore.set(true);
    this.api
      .listVideos({
        q: this.q().trim() || undefined,
        folderId: this.folderId(),
        tag: this.tag(),
        favorite: this.favoritesOnly() || undefined,
        sort: this.sort(),
        page: nextPage,
        size: PAGE_SIZE,
      })
      .subscribe({
        next: (result) => {
          this.videos.update((current) => [...current, ...result.items]);
          this.page.set(nextPage);
          this.hasMore.set(result.hasMore);
          this.loadingMore.set(false);
        },
        error: (error) => {
          this.loadingMore.set(false);
          this.toast.error(apiErrorMessage(error, 'Could not load more vlogs.'));
        },
      });
  }

  private loadFolders(): void {
    this.api.listFolders().subscribe({
      next: (folders) => this.folders.set(folders),
      error: () => undefined,
    });
  }

  private loadTags(): void {
    this.api.listTags().subscribe({
      next: (tags) => this.tags.set(tags),
      error: () => undefined,
    });
  }

  private loadResume(): void {
    this.api.listResume(8).subscribe({
      next: (entries) => this.resume.set(entries),
      error: () => undefined,
    });
  }

  // ---------------------------------------------------------------- filters

  onSearchInput(value: string): void {
    this.q.set(value);
    if (this.searchTimer) clearTimeout(this.searchTimer);
    this.searchTimer = setTimeout(() => this.commitFilters(), 320);
  }

  immediateSearch(): void {
    if (this.searchTimer) clearTimeout(this.searchTimer);
    this.commitFilters();
  }

  private commitFilters(): void {
    this.navigate({
      q: this.q().trim() || null,
      folder: this.folderId(),
      tag: this.tag(),
      favorite: this.favoritesOnly() ? 1 : null,
      sort: this.sort() === 'recent' ? null : this.sort(),
    });
  }

  setFolder(folder: FolderDto | null): void {
    this.navigate({ folder: folder?.id ?? null, q: this.q().trim() || null, tag: this.tag() });
  }

  setTag(tag: string | null): void {
    this.navigate({ tag, q: this.q().trim() || null, folder: this.folderId() });
  }

  setSort(sort: SortKey): void {
    this.sort.set(sort);
    this.commitFilters();
  }

  toggleFavorites(): void {
    this.favoritesOnly.update((value) => !value);
    this.commitFilters();
  }

  clearFilters(): void {
    this.navigate({ q: null, folder: null, tag: null, favorite: null, sort: null });
  }

  private navigate(params: Record<string, string | number | boolean | null>): void {
    this.router.navigate(['/'], { queryParams: params, replaceUrl: true });
  }

  // ----------------------------------------------------------------- events

  openVideo(video: VideoDto): void {
    this.router.navigate(['/watch', video.id], { queryParams: this.feedQuery() });
  }

  onFavoriteChanged(updated: VideoDto): void {
    this.videos.update((list) => list.map((video) => (video.id === updated.id ? updated : video)));
    this.resume.update((entries) =>
      entries.map((entry) =>
        entry.video.id === updated.id ? { ...entry, video: updated } : entry,
      ),
    );
  }

  toggleFavorite(video: VideoDto): void {
    this.api.toggleFavorite(video.id).subscribe({
      next: (updated) => this.onFavoriteChanged(updated),
      error: (error) => this.toast.error(apiErrorMessage(error, 'Could not update favorites.')),
    });
  }

  requestEdit(video: VideoDto): void {
    this.editing.set(video);
  }

  onSaved(updated: VideoDto): void {
    this.editing.set(null);
    this.videos.update((list) => list.map((video) => (video.id === updated.id ? updated : video)));
    this.loadTags();
    this.loadFolders();
  }

  async deleteVideo(video: VideoDto): Promise<void> {
    const confirmed = await this.confirm.ask({
      title: 'Move to trash?',
      message: `"${video.title}" will be moved to the trash. You can restore it later from the admin area.`,
      confirmLabel: 'Move to trash',
      danger: true,
    });
    if (!confirmed) return;
    this.api.deleteVideo(video.id).subscribe({
      next: () => {
        this.videos.update((list) => list.filter((item) => item.id !== video.id));
        this.total.update((value) => Math.max(0, value - 1));
        this.resume.update((entries) => entries.filter((entry) => entry.video.id !== video.id));
        this.toast.success('Moved to trash.');
      },
      error: (error) => this.toast.error(apiErrorMessage(error, 'Could not delete the video.')),
    });
  }

  async removeFolder(folder: FolderDto): Promise<void> {
    const confirmed = await this.confirm.ask({
      title: `Delete "${folder.name}"?`,
      message: 'The folder is removed. Videos stay in your library and simply lose their folder.',
      confirmLabel: 'Delete folder',
      danger: true,
    });
    if (!confirmed) return;
    this.api.deleteFolder(folder.id).subscribe({
      next: () => {
        this.toast.success('Folder deleted.');
        this.loadFolders();
        if (this.folderId() === folder.id) this.setFolder(null);
      },
      error: (error) => this.toast.error(apiErrorMessage(error, 'Could not delete the folder.')),
    });
  }

  private handleShortcut(event: KeyboardEvent): void {
    const target = event.target as HTMLElement | null;
    const typing =
      target?.tagName === 'INPUT' ||
      target?.tagName === 'TEXTAREA' ||
      target?.isContentEditable === true;
    if (event.key === '/' && !typing) {
      event.preventDefault();
      this.searchInput()?.nativeElement.focus();
    }
    if (event.key === 'Escape' && typing && target === this.searchInput()?.nativeElement) {
      (target as HTMLInputElement).blur();
      if (this.q()) {
        this.q.set('');
        this.commitFilters();
      }
    }
  }

  // ---------------------------------------------------------------- display

  readonly duration = formatDuration;
  readonly views = formatCount;
  readonly relative = timeAgo;

  resumePercent(entry: ResumeEntry): number {
    if (!entry.durationMs) return 0;
    return Math.min(100, Math.round((entry.positionMs / entry.durationMs) * 100));
  }

  remaining(entry: ResumeEntry): string {
    const left = Math.max(0, (entry.durationMs || 0) - (entry.positionMs || 0));
    return formatDuration(left);
  }
}
