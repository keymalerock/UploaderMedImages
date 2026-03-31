import { Component, inject } from '@angular/core';
import { NotificationService } from '@core/services/notification.service';

@Component({
  selector: 'app-toast-container',
  standalone: true,
  template: `
    <div class="toast-container">
      @for (toast of notificationService.toasts(); track toast.id) {
        <div class="toast toast-{{ toast.type }} animate-fade-in" (click)="notificationService.dismiss(toast.id)">
          <span class="toast-icon">
            @switch (toast.type) {
              @case ('success') { ✓ }
              @case ('error') { ✕ }
              @case ('warning') { ⚠ }
              @case ('info') { ℹ }
            }
          </span>
          <span class="toast-message">{{ toast.message }}</span>
        </div>
      }
    </div>
  `,
  styles: [`
    .toast-container {
      position: fixed;
      bottom: 20px;
      right: 20px;
      z-index: 9999;
      display: flex;
      flex-direction: column;
      gap: 8px;
      max-width: 400px;
    }

    .toast {
      display: flex;
      align-items: center;
      gap: 10px;
      padding: 12px 16px;
      border-radius: var(--radius-md);
      cursor: pointer;
      font-size: 0.85rem;
      box-shadow: var(--shadow-lg);
      transition: opacity var(--transition-fast);

      &:hover { opacity: 0.85; }
    }

    .toast-success {
      background: #16382a;
      border: 1px solid #22c55e40;
      color: var(--color-success);
    }

    .toast-error {
      background: #3b1a1a;
      border: 1px solid #ef444440;
      color: var(--color-error);
    }

    .toast-warning {
      background: #3b2e12;
      border: 1px solid #f59e0b40;
      color: var(--color-warning);
    }

    .toast-info {
      background: #1a2740;
      border: 1px solid #3b82f640;
      color: var(--color-info);
    }

    .toast-icon {
      font-size: 1rem;
      flex-shrink: 0;
    }

    .toast-message {
      color: var(--color-text-primary);
    }
  `],
})
export class ToastContainerComponent {
  protected readonly notificationService = inject(NotificationService);
}
