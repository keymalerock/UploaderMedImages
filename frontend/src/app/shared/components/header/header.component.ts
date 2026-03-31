import { Component } from '@angular/core';
import { RouterLink } from '@angular/router';

@Component({
  selector: 'app-header',
  standalone: true,
  imports: [RouterLink],
  template: `
    <header class="header">
      <div class="header-inner">
        <a routerLink="/" class="logo">
          <span class="logo-icon">⬡</span>
          <span class="logo-text">Uploader Downloader</span>
        </a>
        <nav class="header-nav">
          <span class="header-env">DEV</span>
        </nav>
      </div>
    </header>
  `,
  styles: [`
    .header {
      background: var(--color-surface);
      border-bottom: 1px solid var(--color-border);
      position: sticky;
      top: 0;
      z-index: 100;
      backdrop-filter: blur(12px);
    }

    .header-inner {
      max-width: 1200px;
      margin: 0 auto;
      padding: 0 20px;
      height: 56px;
      display: flex;
      align-items: center;
      justify-content: space-between;
    }

    .logo {
      display: flex;
      align-items: center;
      gap: 10px;
      color: var(--color-text-primary);
      text-decoration: none;
      font-weight: 600;
      font-size: 1rem;
    }

    .logo-icon {
      font-size: 1.4rem;
      color: var(--color-accent);
    }

    .header-nav {
      display: flex;
      align-items: center;
      gap: 12px;
    }

    .header-env {
      padding: 3px 10px;
      border-radius: var(--radius-full);
      background: var(--color-accent-subtle);
      color: var(--color-accent);
      font-size: 0.7rem;
      font-weight: 700;
      letter-spacing: 1px;
    }
  `],
})
export class HeaderComponent {}
