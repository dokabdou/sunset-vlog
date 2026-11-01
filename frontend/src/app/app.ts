import { ChangeDetectionStrategy, Component, OnInit, computed, inject } from '@angular/core';
import { RouterLink, RouterLinkActive, RouterOutlet } from '@angular/router';
import { AuthService } from './core/auth.service';
import { IconComponent } from './shared/icon.component';
import { ToastHostComponent } from './shared/toast-host.component';
import { ConfirmHostComponent } from './shared/confirm-host.component';

interface NavItem {
  label: string;
  path: string;
  icon: string;
  exact: boolean;
}

@Component({
  selector: 'app-root',
  imports: [
    RouterOutlet,
    RouterLink,
    RouterLinkActive,
    IconComponent,
    ToastHostComponent,
    ConfirmHostComponent,
  ],
  templateUrl: './app.html',
  styleUrl: './app.scss',
  changeDetection: ChangeDetectionStrategy.OnPush,
})
export class App implements OnInit {
  readonly auth = inject(AuthService);
  readonly initial = computed(() => (this.auth.username() ?? 'A').charAt(0).toUpperCase());

  readonly navItems: NavItem[] = [
    { label: 'Home', path: '/', icon: 'home', exact: true },
    { label: 'Folders', path: '/folders', icon: 'folder', exact: false },
    { label: 'Import', path: '/import', icon: 'upload', exact: false },
    { label: 'Admin', path: '/admin', icon: 'settings', exact: false },
  ];

  ngOnInit(): void {
    // Refresh the username / must-change-password flag after a page reload.
    if (this.auth.isAuthenticated()) {
      this.auth.loadMe();
    }
  }

  signOut(): void {
    this.auth.logout();
  }
}
