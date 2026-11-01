import { ChangeDetectionStrategy, Component, inject } from '@angular/core';
import { ConfirmService } from '../core/confirm.service';
import { IconComponent } from './icon.component';

@Component({
  selector: 'app-confirm-host',
  standalone: true,
  imports: [IconComponent],
  changeDetection: ChangeDetectionStrategy.OnPush,
  template: `
    @if (confirm.state(); as state) {
      <div class="dialog-backdrop" (click)="confirm.respond(false)" role="presentation">
        <div
          class="dialog confirm-dialog"
          role="alertdialog"
          aria-modal="true"
          aria-labelledby="confirm-title"
          (click)="$event.stopPropagation()"
        >
          <div class="confirm-icon" [class.danger]="state.danger">
            <app-icon [name]="state.danger ? 'alert' : 'info'" [size]="22" />
          </div>
          <h2 class="dialog-title" id="confirm-title">{{ state.title }}</h2>
          <p class="dialog-sub">{{ state.message }}</p>
          <div class="dialog-actions">
            <button type="button" class="btn btn-ghost" (click)="confirm.respond(false)">
              {{ state.cancelLabel || 'Cancel' }}
            </button>
            <button
              type="button"
              class="btn"
              [class.btn-danger]="state.danger"
              [class.btn-primary]="!state.danger"
              (click)="confirm.respond(true)"
            >
              {{ state.confirmLabel || 'Confirm' }}
            </button>
          </div>
        </div>
      </div>
    }
  `,
  styles: [
    `
      .confirm-dialog {
        max-width: 460px;
      }
      .confirm-icon {
        width: 46px;
        height: 46px;
        border-radius: 14px;
        display: grid;
        place-items: center;
        margin-bottom: 16px;
        color: var(--orange-bright);
        background: rgba(255, 122, 41, 0.12);
        border: 1px solid rgba(255, 122, 41, 0.3);
      }
      .confirm-icon.danger {
        color: #ff8484;
        background: rgba(255, 77, 77, 0.1);
        border-color: rgba(255, 77, 77, 0.3);
      }
    `,
  ],
})
export class ConfirmHostComponent {
  readonly confirm = inject(ConfirmService);
}
