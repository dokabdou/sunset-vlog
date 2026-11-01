import { Routes } from '@angular/router';
import { authGuard, loginGuard } from './core/auth.guard';

export const routes: Routes = [
  {
    path: 'login',
    canActivate: [loginGuard],
    loadComponent: () => import('./pages/login/login.page').then((m) => m.LoginPage),
    title: 'Sign in · Sunset Vlogs',
  },
  {
    // Public shared folder: no authGuard, the token scopes the content.
    path: 's/:token',
    loadComponent: () => import('./pages/shared/shared.page').then((m) => m.SharedPage),
    title: 'Shared folder · Sunset Vlogs',
  },
  {
    path: '',
    canActivate: [authGuard],
    loadComponent: () => import('./pages/home/home.page').then((m) => m.HomePage),
    title: 'Sunset Vlogs',
  },
  {
    path: 'folders',
    canActivate: [authGuard],
    loadComponent: () => import('./pages/folders/folders.page').then((m) => m.FoldersPage),
    title: 'Folders · Sunset Vlogs',
  },
  {
    path: 'import',
    canActivate: [authGuard],
    loadComponent: () => import('./pages/import/import.page').then((m) => m.ImportPage),
    title: 'Import · Sunset Vlogs',
  },
  {
    path: 'watch/:id',
    canActivate: [authGuard],
    loadComponent: () => import('./pages/watch/watch.page').then((m) => m.WatchPage),
    title: 'Watch · Sunset Vlogs',
  },
  {
    path: 'admin',
    canActivate: [authGuard],
    loadComponent: () => import('./pages/admin/admin.page').then((m) => m.AdminPage),
    title: 'Admin · Sunset Vlogs',
  },
  { path: '**', redirectTo: '' },
];
