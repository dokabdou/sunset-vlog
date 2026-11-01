import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { IconComponent } from './icon.component';
import { ToastService } from '../core/toast.service';

@Component({
  selector: 'app-toast-host',
  standalone: true,
  imports: [IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    <div class="toast-stack" role="status" aria-live="polite">
      @for (toast of toasts.toasts(); track toast.id) {
        <div class="toast" [class]="'toast toast-' + toast.kind">
          <app-icon
            [name]="toast.kind === 'error' ? 'alert' : toast.kind === 'success' ? 'check' : 'info'"
            [size]="18"
          />
          <span class="toast-message">{{ toast.message }}</span>
          <button
            class="toast-close"
            type="button"
            (click)="toasts.dismiss(toast.id)"
            aria-label="Dismiss"
          >
            <app-icon name="close" [size]="15" />
          </button>
        </div>
      }
    </div>
  `,
  styles: [
    `
      .toast-stack {
        position: fixed;
        right: 22px;
        bottom: 22px;
        z-index: 2000;
        display: flex;
        flex-direction: column;
        gap: 10px;
        max-width: min(420px, calc(100vw - 44px));
      }
      .toast {
        display: flex;
        align-items: center;
        gap: 11px;
        padding: 12px 14px;
        border-radius: 14px;
        background: rgba(23, 23, 30, 0.96);
        border: 1px solid var(--line-strong);
        box-shadow: 0 16px 40px rgba(0, 0, 0, 0.5);
        backdrop-filter: blur(12px);
        color: var(--text);
        animation: toast-in 0.28s var(--ease);
        font-size: 13.5px;
      }
      .toast-success app-icon {
        color: #63d29a;
      }
      .toast-error app-icon {
        color: #ff7b7b;
      }
      .toast-info app-icon {
        color: var(--orange-bright);
      }
      .toast-message {
        flex: 1;
        line-height: 1.45;
      }
      .toast-close {
        background: none;
        border: none;
        padding: 3px;
        color: var(--muted);
        display: inline-flex;
      }
      .toast-close:hover {
        color: var(--text);
      }
      @keyframes toast-in {
        from {
          opacity: 0;
          transform: translateY(10px) scale(0.98);
        }
      }
      @media (max-width: 640px) {
        .toast-stack {
          left: 14px;
          right: 14px;
          bottom: calc(78px + env(safe-area-inset-bottom, 0px));
        }
      }
    `,
  ],
})
export class ToastHostComponent {
  readonly toasts = inject(ToastService);
}
