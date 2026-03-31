import { Component, computed, DestroyRef, inject, OnInit, signal } from '@angular/core';
import { CommonModule } from '@angular/common';
import { ActivatedRoute, RouterLink } from '@angular/router';
import { FileApiService } from '@core/services/file-api.service';
import { NotificationService } from '@core/services/notification.service';
import { AuditLogEntry, FileMetadata } from '@core/models/file-metadata.model';
import { FileSizePipe } from '@shared/pipes/file-size.pipe';
import { RelativeTimePipe } from '@shared/pipes/relative-time.pipe';
import {
  getProcessingDisplay,
  getScanDisplay,
  getTransferDisplay,
  getFileIcon,
} from '@shared/utils/status.utils';

@Component({
  selector: 'app-file-detail',
  standalone: true,
  imports: [CommonModule, RouterLink, FileSizePipe, RelativeTimePipe],
  template: `
    <div class="detail-page">
      <!-- Back nav -->
      <a routerLink="/" class="back-link">← Back to files</a>

      @if (loading()) {
        <div class="loading-state">
          <span class="spinner"></span>
          <p>Loading file details...</p>
        </div>
      } @else if (file()) {
        <!-- File header -->
        <div class="file-header animate-fade-in">
          <div class="file-header-left">
            <span class="file-icon-lg">{{ getIcon(file()!.contentType) }}</span>
            <div>
              <h1 class="file-title">{{ file()!.originalFilename }}</h1>
              <p class="file-subtitle">
                {{ file()!.fileSize | fileSize }} · {{ file()!.contentType }} · {{ file()!.uploadedAt | relativeTime }}
              </p>
            </div>
          </div>
          <div class="file-header-actions">
            <button
              class="btn btn-primary"
              (click)="downloadFile()"
              [disabled]="!canDownload() || downloading()"
              [title]="downloadHint()"
            >
              @if (downloading()) {
                <span class="spinner"></span>
              }
              Download from PACS
            </button>
            <button class="btn btn-outline" (click)="refresh()">Refresh</button>
          </div>
        </div>

        <!-- Download availability hint -->
        @if (file() && !canDownload()) {
          <div class="download-hint animate-fade-in">
            @if (isProcessing()) {
              <span class="hint-icon">&#8987;</span>
              <span>File is being processed. Download will be available once the PACS transfer completes.</span>
            } @else if (file()!.transferStatus === 'FAILED') {
              <span class="hint-icon">&#9888;</span>
              <span>PACS transfer failed. The file cannot be downloaded.</span>
            } @else if (file()!.scanStatus === 'INFECTED') {
              <span class="hint-icon">&#9888;</span>
              <span>File was flagged by the virus scanner and cannot be downloaded.</span>
            }
          </div>
        }

        <!-- Status cards -->
        <div class="status-grid animate-fade-in">
          <div class="status-card">
            <span class="status-card-label">Processing</span>
            <span [class]="'badge ' + getProcessing(file()!.processingStatus).badgeClass">
              {{ getProcessing(file()!.processingStatus).icon }}
              {{ getProcessing(file()!.processingStatus).label }}
            </span>
          </div>
          <div class="status-card">
            <span class="status-card-label">Virus Scan</span>
            <span [class]="'badge ' + getScan(file()!.scanStatus).badgeClass">
              {{ getScan(file()!.scanStatus).icon }}
              {{ getScan(file()!.scanStatus).label }}
            </span>
          </div>
          <div class="status-card">
            <span class="status-card-label">PACS Transfer</span>
            <span [class]="'badge ' + getTransfer(file()!.transferStatus).badgeClass">
              {{ getTransfer(file()!.transferStatus).icon }}
              {{ getTransfer(file()!.transferStatus).label }}
            </span>
          </div>
          <div class="status-card">
            <span class="status-card-label">Retries</span>
            <span class="status-card-value">{{ file()!.retryCount }}</span>
          </div>
        </div>

        <!-- Detail table -->
        <div class="detail-section animate-fade-in">
          <h2 class="section-title">Metadata</h2>
          <div class="detail-table">
            <div class="detail-row">
              <span class="detail-key">File ID</span>
              <span class="detail-value mono">{{ file()!.fileId }}</span>
            </div>
            <div class="detail-row">
              <span class="detail-key">Tenant</span>
              <span class="detail-value">{{ file()!.tenantId }}</span>
            </div>
            <div class="detail-row">
              <span class="detail-key">SHA-256</span>
              <span class="detail-value mono">{{ file()!.sha256Hash || '—' }}</span>
            </div>
            @if (file()!.pacsObjectKey) {
              <div class="detail-row">
                <span class="detail-key">PACS Key</span>
                <span class="detail-value mono">{{ file()!.pacsObjectKey }}</span>
              </div>
            }
            @if (file()!.errorMessage) {
              <div class="detail-row detail-row-error">
                <span class="detail-key">Error</span>
                <span class="detail-value">{{ file()!.errorMessage }}</span>
              </div>
            }
            <div class="detail-row">
              <span class="detail-key">Uploaded</span>
              <span class="detail-value">{{ file()!.uploadedAt | date:'medium' }}</span>
            </div>
            <div class="detail-row">
              <span class="detail-key">Updated</span>
              <span class="detail-value">{{ file()!.updatedAt | date:'medium' }}</span>
            </div>
          </div>
        </div>

        <!-- Audit trail -->
        <div class="detail-section animate-fade-in">
          <h2 class="section-title">Audit Trail</h2>
          @if (auditLoading()) {
            <div class="loading-state-sm">
              <span class="spinner"></span>
            </div>
          } @else if (audit().length === 0) {
            <p class="empty-hint">No audit entries yet</p>
          } @else {
            <div class="audit-list">
              @for (entry of audit(); track entry.id) {
                <div class="audit-entry">
                  <div class="audit-dot-line">
                    <span class="audit-dot"></span>
                    @if (!$last) {
                      <span class="audit-line"></span>
                    }
                  </div>
                  <div class="audit-content">
                    <div class="audit-header">
                      <span class="audit-action">{{ entry.action }}</span>
                      <span class="audit-time">{{ entry.createdAt | relativeTime }}</span>
                    </div>
                    <p class="audit-details">{{ entry.details }}</p>
                    <p class="audit-actor">by {{ entry.performedBy }}</p>
                  </div>
                </div>
              }
            </div>
          }
        </div>
      } @else {
        <div class="empty-state">
          <p>File not found</p>
          <a routerLink="/" class="btn btn-outline btn-sm">Go back</a>
        </div>
      }
    </div>
  `,
  styles: [`
    .detail-page {
      display: flex;
      flex-direction: column;
      gap: 24px;
    }

    .back-link {
      font-size: 0.85rem;
      color: var(--color-text-secondary);
      display: inline-flex;
      align-items: center;
      gap: 4px;

      &:hover { color: var(--color-accent); }
    }

    .loading-state {
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 8px;
      padding: 60px 20px;
      color: var(--color-text-muted);
    }

    .loading-state-sm {
      padding: 20px;
      display: flex;
      justify-content: center;
    }

    /* ── File header ───────────────────────────── */
    .file-header {
      display: flex;
      align-items: center;
      justify-content: space-between;
      gap: 16px;
      flex-wrap: wrap;
    }

    .file-header-left {
      display: flex;
      align-items: center;
      gap: 14px;
      min-width: 0;
    }

    .file-icon-lg { font-size: 2.2rem; }

    .file-title {
      font-size: 1.25rem;
      font-weight: 600;
      word-break: break-all;
    }

    .file-subtitle {
      font-size: 0.8rem;
      color: var(--color-text-muted);
      margin-top: 2px;
    }

    .file-header-actions {
      display: flex;
      gap: 8px;
      flex-shrink: 0;
    }

    /* ── Status grid ───────────────────────────── */
    .status-grid {
      display: grid;
      grid-template-columns: repeat(auto-fit, minmax(180px, 1fr));
      gap: 10px;
    }

    .status-card {
      background: var(--color-surface);
      border: 1px solid var(--color-border);
      border-radius: var(--radius-md);
      padding: 14px 16px;
      display: flex;
      flex-direction: column;
      gap: 8px;
    }

    .status-card-label {
      font-size: 0.7rem;
      font-weight: 600;
      text-transform: uppercase;
      letter-spacing: 0.8px;
      color: var(--color-text-muted);
    }

    .status-card-value {
      font-size: 1.3rem;
      font-weight: 600;
    }

    /* ── Detail section ────────────────────────── */
    .detail-section {
      background: var(--color-surface);
      border: 1px solid var(--color-border);
      border-radius: var(--radius-md);
      padding: 20px;
    }

    .section-title {
      font-size: 1rem;
      font-weight: 600;
      margin-bottom: 16px;
    }

    .detail-table {
      display: flex;
      flex-direction: column;
    }

    .detail-row {
      display: flex;
      padding: 8px 0;
      border-bottom: 1px solid var(--color-border);
      gap: 16px;

      &:last-child { border-bottom: none; }
    }

    .detail-row-error .detail-value {
      color: var(--color-error);
    }

    .detail-key {
      flex: 0 0 120px;
      font-size: 0.8rem;
      color: var(--color-text-muted);
      font-weight: 500;
    }

    .detail-value {
      font-size: 0.85rem;
      color: var(--color-text-primary);
      word-break: break-all;
    }

    .mono {
      font-family: 'SF Mono', 'Consolas', 'Liberation Mono', monospace;
      font-size: 0.78rem;
    }

    /* ── Audit trail ───────────────────────────── */
    .empty-hint {
      font-size: 0.85rem;
      color: var(--color-text-muted);
    }

    .audit-list {
      display: flex;
      flex-direction: column;
    }

    .audit-entry {
      display: flex;
      gap: 14px;
    }

    .audit-dot-line {
      display: flex;
      flex-direction: column;
      align-items: center;
      flex-shrink: 0;
      width: 12px;
      padding-top: 6px;
    }

    .audit-dot {
      width: 8px;
      height: 8px;
      border-radius: 50%;
      background: var(--color-accent);
      flex-shrink: 0;
    }

    .audit-line {
      width: 2px;
      flex: 1;
      background: var(--color-border);
      margin-top: 4px;
    }

    .audit-content {
      padding-bottom: 20px;
      min-width: 0;
    }

    .audit-header {
      display: flex;
      align-items: center;
      gap: 10px;
    }

    .audit-action {
      font-size: 0.8rem;
      font-weight: 600;
      color: var(--color-text-primary);
    }

    .audit-time {
      font-size: 0.7rem;
      color: var(--color-text-muted);
    }

    .audit-details {
      font-size: 0.8rem;
      color: var(--color-text-secondary);
      margin-top: 3px;
    }

    .audit-actor {
      font-size: 0.7rem;
      color: var(--color-text-muted);
      margin-top: 2px;
    }

    .empty-state {
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 12px;
      padding: 60px 20px;
      color: var(--color-text-muted);
    }

    /* ── Download hint ────────────────────────── */
    .download-hint {
      display: flex;
      align-items: center;
      gap: 10px;
      padding: 12px 16px;
      border-radius: var(--radius-md);
      background: var(--color-surface);
      border: 1px solid var(--color-border);
      font-size: 0.85rem;
      color: var(--color-text-secondary);
    }

    .hint-icon {
      font-size: 1.1rem;
      flex-shrink: 0;
    }
  `],
})
export class FileDetailComponent implements OnInit {
  private readonly route = inject(ActivatedRoute);
  private readonly fileApi = inject(FileApiService);
  private readonly notify = inject(NotificationService);
  private readonly destroyRef = inject(DestroyRef);

  readonly file = signal<FileMetadata | null>(null);
  readonly audit = signal<AuditLogEntry[]>([]);
  readonly loading = signal(true);
  readonly auditLoading = signal(true);
  readonly downloading = signal(false);

  readonly canDownload = computed(() => {
    const f = this.file();
    return f !== null && f.transferStatus === 'COMPLETED' && f.pacsObjectKey !== null;
  });

  readonly downloadHint = computed(() => {
    if (this.canDownload()) return 'Download file from PACS';
    const f = this.file();
    if (!f) return '';
    if (f.transferStatus === 'FAILED') return 'PACS transfer failed — file not available';
    if (f.scanStatus === 'INFECTED') return 'File blocked by virus scanner';
    return 'File is still being processed';
  });

  readonly isProcessing = computed(() => {
    const f = this.file();
    if (!f) return false;
    return ['UPLOADED', 'SCANNING', 'SCAN_PASSED', 'TRANSFERRING'].includes(f.processingStatus);
  });

  private stopPolling: () => void = () => {};

  protected readonly getProcessing = getProcessingDisplay;
  protected readonly getScan = getScanDisplay;
  protected readonly getTransfer = getTransferDisplay;
  protected readonly getIcon = getFileIcon;

  ngOnInit(): void {
    const fileId = this.route.snapshot.paramMap.get('id');
    if (fileId) {
      this.loadFile(fileId);
      this.loadAudit(fileId);
      this.startPolling(fileId);
    }
  }

  refresh(): void {
    const fileId = this.route.snapshot.paramMap.get('id');
    if (fileId) {
      this.loadFile(fileId);
      this.loadAudit(fileId);
    }
  }

  downloadFile(): void {
    const f = this.file();
    if (!f) return;

    this.downloading.set(true);
    this.fileApi.downloadFile(f.fileId).subscribe({
      next: (blob) => {
        const url = URL.createObjectURL(blob);
        const anchor = document.createElement('a');
        anchor.href = url;
        anchor.download = f.originalFilename;
        anchor.click();
        URL.revokeObjectURL(url);
        this.downloading.set(false);
        this.notify.success('File downloaded from PACS');
      },
      error: (err) => {
        this.downloading.set(false);
        const msg = err?.error?.message || 'Failed to download file from PACS';
        this.notify.error(msg);
      },
    });
  }

  private loadFile(fileId: string): void {
    this.fileApi.getFileStatus(fileId).subscribe({
      next: (data) => {
        this.file.set(data);
        this.loading.set(false);

        if (this.isTerminalStatus(data.processingStatus)) {
          this.stopPolling();
        }
      },
      error: () => {
        this.loading.set(false);
        this.notify.error('Failed to load file details');
      },
    });
  }

  private loadAudit(fileId: string): void {
    this.auditLoading.set(true);
    this.fileApi.getAuditTrail(fileId).subscribe({
      next: (data) => {
        this.audit.set(data);
        this.auditLoading.set(false);
      },
      error: () => {
        this.auditLoading.set(false);
      },
    });
  }

  private startPolling(fileId: string): void {
    const timer = setInterval(() => {
      this.loadFile(fileId);
      this.loadAudit(fileId);
    }, 5000);

    this.stopPolling = () => {
      clearInterval(timer);
      this.stopPolling = () => {};
    };

    this.destroyRef.onDestroy(() => this.stopPolling());
  }

  private isTerminalStatus(status: string): boolean {
    return ['TRANSFERRED', 'TRANSFER_FAILED', 'SCAN_FAILED'].includes(status);
  }
}
