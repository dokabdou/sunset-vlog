import { HttpClient, HttpParams } from '@angular/common/http';
import { Injectable, inject } from '@angular/core';
import { Observable } from 'rxjs';
import {
  ExportResultDto,
  FolderDto,
  ImportResultDto,
  LoginResponse,
  MeResponse,
  PageDto,
  ProgressResponse,
  PublicVideoDto,
  SessionInfo,
  SharedFolderDto,
  StatsDto,
  TagDto,
  VideoDto,
  VideoQuery,
} from './models';
import { AuthService } from './auth.service';

const API = '/api';

@Injectable({ providedIn: 'root' })
export class ApiService {
  private readonly http = inject(HttpClient);
  private readonly auth = inject(AuthService);

  // ------------------------------------------------------------------ auth

  login(username: string, password: string): Observable<LoginResponse> {
    return this.http.post<LoginResponse>(`${API}/auth/login`, { username, password });
  }

  me(): Observable<MeResponse> {
    return this.http.get<MeResponse>(`${API}/auth/me`);
  }

  logout(): Observable<void> {
    return this.http.post<void>(`${API}/auth/logout`, {});
  }

  changePassword(currentPassword: string, newPassword: string): Observable<LoginResponse> {
    return this.http.post<LoginResponse>(`${API}/auth/password`, { currentPassword, newPassword });
  }

  // ----------------------------------------------------------------- videos

  listVideos(query: VideoQuery): Observable<PageDto<VideoDto>> {
    let params = new HttpParams();
    if (query.q) params = params.set('q', query.q);
    if (query.folderId != null) params = params.set('folderId', query.folderId);
    if (query.tag) params = params.set('tag', query.tag);
    if (query.favorite) params = params.set('favorite', true);
    if (query.sort) params = params.set('sort', query.sort);
    params = params.set('page', query.page ?? 0);
    params = params.set('size', query.size ?? 60);
    return this.http.get<PageDto<VideoDto>>(`${API}/videos`, { params });
  }

  getVideo(id: number): Observable<VideoDto> {
    return this.http.get<VideoDto>(`${API}/videos/${id}`);
  }

  updateVideo(
    id: number,
    patch: {
      title?: string;
      description?: string | null;
      folderId?: number | null;
      tags?: string[];
      favorite?: boolean;
    },
  ): Observable<VideoDto> {
    return this.http.patch<VideoDto>(`${API}/videos/${id}`, patch);
  }

  toggleFavorite(id: number): Observable<VideoDto> {
    return this.http.post<VideoDto>(`${API}/videos/${id}/favorite`, {});
  }

  deleteVideo(id: number, permanent = false): Observable<void> {
    return this.http.delete<void>(`${API}/videos/${id}`, {
      params: new HttpParams().set('permanent', permanent),
    });
  }

  restoreVideo(id: number): Observable<VideoDto> {
    return this.http.post<VideoDto>(`${API}/videos/${id}/restore`, {});
  }

  listTrash(): Observable<VideoDto[]> {
    return this.http.get<VideoDto[]>(`${API}/videos/trash`);
  }

  listResume(
    limit = 12,
  ): Observable<
    {
      video: VideoDto;
      positionMs: number;
      durationMs: number;
      completed: boolean;
      updatedAt: string;
    }[]
  > {
    return this.http.get<any[]>(`${API}/videos/resume`, {
      params: new HttpParams().set('limit', limit),
    });
  }

  recordView(id: number): Observable<void> {
    return this.http.post<void>(`${API}/videos/${id}/view`, {});
  }

  saveProgress(id: number, positionMs: number, durationMs: number): Observable<ProgressResponse> {
    return this.http.put<ProgressResponse>(`${API}/videos/${id}/progress`, {
      positionMs,
      durationMs,
    });
  }

  clearProgress(id: number): Observable<void> {
    return this.http.delete<void>(`${API}/videos/${id}/progress`);
  }

  // ---------------------------------------------------------------- folders

  listFolders(): Observable<FolderDto[]> {
    return this.http.get<FolderDto[]>(`${API}/folders`);
  }

  createFolder(name: string, description?: string, color?: string): Observable<FolderDto> {
    return this.http.post<FolderDto>(`${API}/folders`, { name, description, color });
  }

  updateFolder(
    id: number,
    patch: { name?: string; description?: string; color?: string },
  ): Observable<FolderDto> {
    return this.http.patch<FolderDto>(`${API}/folders/${id}`, patch);
  }

  deleteFolder(id: number, moveVideosToTrash = false): Observable<void> {
    return this.http.delete<void>(`${API}/folders/${id}`, {
      params: new HttpParams().set('moveVideosToTrash', moveVideosToTrash),
    });
  }

  /** Publishes a folder (idempotent) or rotates its public link. */
  shareFolder(id: number, rotate = false): Observable<FolderDto> {
    return this.http.post<FolderDto>(
      `${API}/folders/${id}/share`,
      {},
      {
        params: new HttpParams().set('rotate', rotate),
      },
    );
  }

  /** Revokes the public link; old URLs answer 404 immediately. */
  unshareFolder(id: number): Observable<FolderDto> {
    return this.http.delete<FolderDto>(`${API}/folders/${id}/share`);
  }

  // ------------------------------------------------------------- public share

  publicFolder(token: string, page = 0, size = 24): Observable<SharedFolderDto> {
    const params = new HttpParams().set('page', page).set('size', size);
    return this.http.get<SharedFolderDto>(`${API}/public/folders/${encodeURIComponent(token)}`, {
      params,
    });
  }

  publicVideos(token: string, page = 0, size = 24): Observable<PageDto<PublicVideoDto>> {
    const params = new HttpParams().set('page', page).set('size', size);
    return this.http.get<PageDto<PublicVideoDto>>(
      `${API}/public/folders/${encodeURIComponent(token)}/videos`,
      { params },
    );
  }

  recordPublicView(token: string, videoId: number): Observable<void> {
    return this.http.post<void>(
      `${API}/public/folders/${encodeURIComponent(token)}/videos/${videoId}/view`,
      {},
    );
  }

  // ------------------------------------------------------------------- tags

  listTags(): Observable<TagDto[]> {
    return this.http.get<TagDto[]>(`${API}/tags`);
  }

  // ------------------------------------------------------------------ admin

  stats(): Observable<StatsDto> {
    return this.http.get<StatsDto>(`${API}/admin/stats`);
  }

  exportArchive(): Observable<ExportResultDto> {
    return this.http.post<ExportResultDto>(`${API}/admin/export`, {});
  }

  importArchive(file: File): Observable<ImportResultDto> {
    const form = new FormData();
    form.append('file', file, file.name);
    return this.http.post<ImportResultDto>(`${API}/admin/import/archive`, form);
  }

  reindex(): Observable<{ processed: number; thumbnails: number; failed: number }> {
    return this.http.post<{ processed: number; thumbnails: number; failed: number }>(
      `${API}/admin/reindex`,
      {},
    );
  }

  maintenance(): Observable<Record<string, unknown>> {
    return this.http.post<Record<string, unknown>>(`${API}/admin/maintenance`, {});
  }

  emptyTrash(): Observable<{ purged: number }> {
    return this.http.post<{ purged: number }>(`${API}/admin/trash/empty`, {});
  }

  sessions(): Observable<SessionInfo[]> {
    return this.http.get<SessionInfo[]>(`${API}/admin/sessions`);
  }

  health(): Observable<Record<string, unknown>> {
    return this.http.get<Record<string, unknown>>(`${API}/health`);
  }

  // ------------------------------------------------------------------ media

  /** Adds the session token to a media URL (used by <img> and <video>). */
  signMedia(url: string | null | undefined): string {
    if (!url) return '';
    const token = this.auth.token();
    if (!token) return url;
    return `${url}${url.includes('?') ? '&' : '?'}token=${encodeURIComponent(token)}`;
  }

  thumbnailUrl(video: VideoDto): string {
    return this.signMedia(video.thumbnailUrl);
  }

  streamUrl(video: VideoDto): string {
    return this.signMedia(video.streamUrl);
  }

  downloadUrl(video: VideoDto): string {
    return this.signMedia(`/media/${video.id}/download`);
  }

  exportDownloadUrl(result: ExportResultDto): string {
    return this.signMedia(result.downloadUrl);
  }
}
