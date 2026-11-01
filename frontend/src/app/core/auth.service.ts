import { HttpClient } from '@angular/common/http';
import { Injectable, computed, inject, signal } from '@angular/core';
import { Router } from '@angular/router';
import { Observable, tap } from 'rxjs';
import { LoginResponse, MeResponse } from './models';

const TOKEN_KEY = 'sunset.token';
const USER_KEY = 'sunset.user';

@Injectable({ providedIn: 'root' })
export class AuthService {
  private readonly http = inject(HttpClient);
  private readonly router = inject(Router);

  readonly token = signal<string | null>(read(TOKEN_KEY));
  readonly username = signal<string | null>(read(USER_KEY));
  readonly mustChangePassword = signal(false);
  readonly isAuthenticated = computed(() => !!this.token());

  login(username: string, password: string): Observable<LoginResponse> {
    return this.http
      .post<LoginResponse>('/api/auth/login', { username, password })
      .pipe(tap((response) => this.applySession(response)));
  }

  loadMe(): void {
    if (!this.token()) return;
    this.http.get<MeResponse>('/api/auth/me').subscribe({
      next: (me) => {
        this.username.set(me.username);
        this.mustChangePassword.set(me.mustChangePassword);
        write(USER_KEY, me.username);
      },
      error: () => this.clearSession(),
    });
  }

  changePassword(currentPassword: string, newPassword: string): Observable<LoginResponse> {
    return this.http
      .post<LoginResponse>('/api/auth/password', { currentPassword, newPassword })
      .pipe(tap((response) => this.applySession(response)));
  }

  logout(): void {
    const token = this.token();
    this.clearSession();
    if (token) {
      // Send the token explicitly: the interceptor only sees the (now cleared) signal.
      this.http
        .post('/api/auth/logout', {}, { headers: { Authorization: `Bearer ${token}` } })
        .subscribe({ error: () => undefined });
    }
    this.router.navigate(['/login']);
  }

  /** Called by the interceptor on a 401. */
  clearSession(): void {
    localStorage.removeItem(TOKEN_KEY);
    localStorage.removeItem(USER_KEY);
    this.token.set(null);
    this.username.set(null);
    this.mustChangePassword.set(false);
  }

  private applySession(response: LoginResponse): void {
    localStorage.setItem(TOKEN_KEY, response.token);
    localStorage.setItem(USER_KEY, response.username);
    this.token.set(response.token);
    this.username.set(response.username);
    this.mustChangePassword.set(response.mustChangePassword);
  }
}

function read(key: string): string | null {
  try {
    return localStorage.getItem(key);
  } catch {
    return null;
  }
}

function write(key: string, value: string): void {
  try {
    localStorage.setItem(key, value);
  } catch {
    /* storage may be unavailable in private mode */
  }
}
