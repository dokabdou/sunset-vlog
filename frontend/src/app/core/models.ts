export interface VideoDto {
  id: number;
  title: string;
  description?: string | null;
  folderId?: number | null;
  folderName?: string | null;
  folderColor?: string | null;
  tags: string[];
  durationMs: number;
  width: number;
  height: number;
  sizeBytes: number;
  mimeType?: string | null;
  originalName?: string | null;
  viewCount: number;
  favorite: boolean;
  deleted: boolean;
  contentHash?: string | null;
  resumePositionMs: number;
  completed: boolean;
  createdAt: string;
  updatedAt: string;
  streamUrl: string;
  thumbnailUrl?: string | null;
}

export interface FolderDto {
  id: number;
  name: string;
  description?: string | null;
  color: string;
  videoCount: number;
  totalDurationMs: number;
  coverVideoId?: number | null;
  createdAt: string;
  /** Present only while the folder is published at /s/<token>. */
  shareToken?: string | null;
}

/** A video as exposed to guests on a shared folder page. */
export interface PublicVideoDto {
  id: number;
  title: string;
  description?: string | null;
  tags: string[];
  durationMs: number;
  width: number;
  height: number;
  viewCount: number;
  createdAt: string;
  streamUrl: string;
  thumbnailUrl?: string | null;
}

export interface SharedFolderDto {
  name: string;
  description?: string | null;
  color: string;
  videoCount: number;
  totalDurationMs: number;
  createdAt: string;
  videos: PageDto<PublicVideoDto>;
}

export interface TagDto {
  name: string;
  count: number;
}

export interface PageDto<T> {
  items: T[];
  total: number;
  page: number;
  size: number;
  totalPages: number;
  hasMore: boolean;
}

export interface ResumeEntry {
  video: VideoDto;
  positionMs: number;
  durationMs: number;
  completed: boolean;
  updatedAt: string;
}

export interface FolderStat {
  id: number;
  name: string;
  color: string;
  videoCount: number;
  totalDurationMs: number;
}

export interface StatsDto {
  videos: number;
  folders: number;
  tags: number;
  favorites: number;
  trashed: number;
  inProgress: number;
  totalDurationMs: number;
  averageDurationMs: number;
  totalSizeBytes: number;
  totalViews: number;
  topTags: TagDto[];
  folderStats: FolderStat[];
  recent: VideoDto[];
  generatedAt: string;
}

export interface LoginResponse {
  token: string;
  username: string;
  expiresAt: string;
  mustChangePassword: boolean;
}

export interface MeResponse {
  username: string;
  mustChangePassword: boolean;
  expiresAt: string;
  expiresInSeconds: number;
}

export interface ImportResultDto {
  imported: number;
  duplicates: number;
  failed: number;
  videos: VideoDto[];
  errors: string[];
}

export interface ExportResultDto {
  fileName: string;
  downloadUrl: string;
  sizeBytes: number;
  videoCount: number;
  folderCount: number;
  createdAt: string;
}

export interface SessionInfo {
  id: number;
  createdAt: string;
  expiresAt: string;
  lastSeenAt: string;
  userAgent: string;
  current: boolean;
}

export interface ProgressResponse {
  positionMs: number;
  durationMs: number;
  completed: boolean;
}

export interface VideoQuery {
  q?: string;
  folderId?: number | null;
  tag?: string | null;
  favorite?: boolean;
  sort?: string;
  page?: number;
  size?: number;
}

export type SortKey = 'recent' | 'oldest' | 'title' | 'duration' | 'shortest' | 'views';
