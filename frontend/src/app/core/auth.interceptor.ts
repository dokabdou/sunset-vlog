import { HttpErrorResponse, HttpInterceptorFn } from '@angular/common/http';
import { inject } from '@angular/core';
import { Router } from '@angular/router';
import { catchError, throwError } from 'rxjs';
import { AuthService } from './auth.service';
import { ToastService } from './toast.service';

/** Adds the bearer token and signs the user out on expired sessions. */
export const authInterceptor: HttpInterceptorFn = (request, next) => {
  const auth = inject(AuthService);
  const router = inject(Router);
  const toast = inject(ToastService);
  const token = auth.token();

  const authorised =
    token && request.url.startsWith('/api')
      ? request.clone({ setHeaders: { Authorization: `Bearer ${token}` } })
      : request;

  return next(authorised).pipe(
    catchError((error: HttpErrorResponse) => {
      const isLogin = request.url.includes('/auth/login');
      if (error.status === 401 && !isLogin) {
        auth.clearSession();
        toast.show('Your session expired. Please sign in again.', 'error');
        router.navigate(['/login'], { queryParams: { expired: 1 } });
      }
      return throwError(() => error);
    }),
  );
};

/** Extracts a human friendly message from an API error body. */
export function apiErrorMessage(error: unknown, fallback = 'Something went wrong'): string {
  const httpError = error as HttpErrorResponse;
  if (!httpError) return fallback;
  if (typeof httpError.error === 'string' && httpError.error.trim()) return httpError.error;
  if (httpError.error?.message) {
    if (typeof httpError.error.message === 'string') return httpError.error.message;
  }
  if (httpError.status === 0) return 'Cannot reach the server. Is the backend running?';
  if (httpError.status === 413) return 'That file is too large to upload.';
  return httpError.message || fallback;
}
