import { Component, inject, OnInit, signal } from '@angular/core';
import { FormsModule } from '@angular/forms';
import { CommonModule } from '@angular/common';
import { RouterLink } from '@angular/router';
import { HttpEventType } from '@angular/common/http';
import { FileApiService } from '@core/services/file-api.service';
import { NotificationService } from '@core/services/notification.service';
import { FileMetadata } from '@core/models/file-metadata.model';
import { FileSizePipe } from '@shared/pipes/file-size.pipe';
import { RelativeTimePipe } from '@shared/pipes/relative-time.pipe';
import { getProcessingDisplay, getFileIcon } from '@shared/utils/status.utils';

interface UploadItem {
  file: File;
  progress: number;
  status: 'pending' | 'uploading' | 'done' | 'error';
  errorMsg?: string;
}

@Component({
  selector: 'app-dashboard',
  standalone: true,
  imports: [CommonModule, FormsModule, RouterLink, FileSizePipe, RelativeTimePipe],
  template: `
    <div class="dashboard">
      <!-- Upload zone -->
      <section class="upload-section">
        <div
          class="dropzone"
          [class.dropzone-active]="isDragOver()"
          (dragover)="onDragOver($event)"
          (dragleave)="onDragLeave()"
          (drop)="onDrop($event)"
          (click)="fileInput.click()"
        >
          <input
            #fileInput
            type="file"
            multiple
            [accept]="acceptedExtensions"
            (change)="onFilesSelected($event)"
            hidden
          />
          <div class="dropzone-content">
            <div class="dropzone-icon">
              @if (isDragOver()) {
                <span class="icon-drop">⬇</span>
              } @else {
                <span class="icon-upload">⬆</span>
              }
            </div>
            <p class="dropzone-title">
              @if (isDragOver()) {
                Drop files here
              } @else {
                Drag & drop files or click to browse
              }
            </p>
            <p class="dropzone-hint">DICOM, PDF, ZIP, TAR — up to 5 GB</p>
          </div>
        </div>

        <!-- Upload queue -->
        @if (uploadQueue().length > 0) {
          <div class="upload-queue">
            @for (item of uploadQueue(); track item.file.name) {
              <div class="upload-item" [class.upload-item-error]="item.status === 'error'">
                <div class="upload-item-info">
                  <span class="upload-item-name">{{ item.file.name }}</span>
                  <span class="upload-item-size">{{ item.file.size | fileSize }}</span>
                </div>
                @if (item.status === 'uploading') {
                  <div class="progress-bar">
                    <div class="progress-fill" [style.width.%]="item.progress"></div>
                  </div>
                  <span class="upload-item-pct">{{ item.progress }}%</span>
                }
                @if (item.status === 'done') {
                  <span class="badge badge-success">Uploaded</span>
                }
                @if (item.status === 'error') {
                  <span class="badge badge-error">Failed</span>
                }
                @if (item.status === 'pending') {
                  <span class="badge badge-neutral">Queued</span>
                }
              </div>
            }
          </div>
        }
      </section>

      <!-- PACS Direct Download -->
      <section class="pacs-section">
        <h2 class="section-title">Download from PACS</h2>
        <p class="pacs-hint">Enter a DICOM Study Instance UID to download directly from the PACS server.</p>
        <div class="pacs-form">
          <input
            type="text"
            class="pacs-input"
            placeholder="e.g. 1.2.840.113564.9.1.2926105344..."
            [ngModel]="studyUid()"
            (ngModelChange)="studyUid.set($event)"
            (keydown.enter)="downloadFromPacs()"
          />
          <button
            class="btn btn-primary"
            (click)="downloadFromPacs()"
            [disabled]="!studyUid().trim() || pacsDownloading()"
          >
            @if (pacsDownloading()) {
              <span class="spinner"></span>
            }
            Download
          </button>
        </div>
        @if (pacsError()) {
          <p class="pacs-error">{{ pacsError() }}</p>
        }
      </section>

      <!-- File list -->
      <section class="files-section">
        <div class="section-header">
          <h2 class="section-title">Files</h2>
          <button class="btn btn-outline btn-sm" (click)="refreshFiles()">
            @if (loading()) {
              <span class="spinner"></span>
            }
            Refresh
          </button>
        </div>

        @if (loading() && files().length === 0) {
          <div class="loading-state">
            <span class="spinner"></span>
            <p>Loading files...</p>
          </div>
        } @else if (files().length === 0) {
          <div class="empty-state">
            <span class="empty-icon">📂</span>
            <p class="empty-title">No files yet</p>
            <p class="empty-hint">Upload your first file to get started</p>
          </div>
        } @else {
          <div class="file-grid">
            @for (file of files(); track file.fileId) {
              <a [routerLink]="['/files', file.fileId]" class="file-card animate-fade-in">
                <div class="file-card-header">
                  <span class="file-icon">{{ getIcon(file.contentType) }}</span>
                  <span [class]="'badge ' + getStatus(file.processingStatus).badgeClass">
                    {{ getStatus(file.processingStatus).icon }}
                    {{ getStatus(file.processingStatus).label }}
                  </span>
                </div>
                <div class="file-card-body">
                  <p class="file-name" [title]="file.originalFilename">{{ file.originalFilename }}</p>
                  <div class="file-meta">
                    <span>{{ file.fileSize | fileSize }}</span>
                    <span class="dot">·</span>
                    <span>{{ file.uploadedAt | relativeTime }}</span>
                  </div>
                </div>
              </a>
            }
          </div>
        }
      </section>
    </div>
  `,
  styles: [`
    .dashboard {
      display: flex;
      flex-direction: column;
      gap: 32px;
    }

    /* ── Upload zone ───────────────────────────── */
    .dropzone {
      border: 2px dashed var(--color-border);
      border-radius: var(--radius-lg);
      padding: 48px 24px;
      text-align: center;
      cursor: pointer;
      transition: all var(--transition-normal);
      background: var(--color-surface);

      &:hover {
        border-color: var(--color-accent);
        background: var(--color-accent-subtle);
      }
    }

    .dropzone-active {
      border-color: var(--color-accent) !important;
      background: var(--color-accent-subtle) !important;
      transform: scale(1.01);
    }

    .dropzone-content {
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 10px;
    }

    .dropzone-icon {
      font-size: 2rem;
      line-height: 1;
    }

    .icon-upload { color: var(--color-text-muted); }
    .icon-drop { color: var(--color-accent); }

    .dropzone-title {
      font-size: 1rem;
      font-weight: 500;
      color: var(--color-text-primary);
    }

    .dropzone-hint {
      font-size: 0.8rem;
      color: var(--color-text-muted);
    }

    /* ── Upload queue ──────────────────────────── */
    .upload-queue {
      display: flex;
      flex-direction: column;
      gap: 6px;
      margin-top: 12px;
    }

    .upload-item {
      display: flex;
      align-items: center;
      gap: 12px;
      padding: 10px 14px;
      background: var(--color-surface);
      border: 1px solid var(--color-border);
      border-radius: var(--radius-md);
    }

    .upload-item-error {
      border-color: var(--color-error);
      background: var(--color-error-subtle);
    }

    .upload-item-info {
      flex: 1;
      min-width: 0;
      display: flex;
      flex-direction: column;
      gap: 2px;
    }

    .upload-item-name {
      font-size: 0.85rem;
      font-weight: 500;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }

    .upload-item-size {
      font-size: 0.75rem;
      color: var(--color-text-muted);
    }

    .progress-bar {
      flex: 1;
      max-width: 200px;
      height: 4px;
      background: var(--color-surface-active);
      border-radius: var(--radius-full);
      overflow: hidden;
    }

    .progress-fill {
      height: 100%;
      background: var(--color-accent);
      border-radius: var(--radius-full);
      transition: width 150ms linear;
    }

    .upload-item-pct {
      font-size: 0.75rem;
      color: var(--color-text-secondary);
      min-width: 36px;
      text-align: right;
    }

    /* ── File list section ─────────────────────── */
    .section-header {
      display: flex;
      align-items: center;
      justify-content: space-between;
      margin-bottom: 16px;
    }

    .section-title {
      font-size: 1.2rem;
      font-weight: 600;
    }

    .loading-state,
    .empty-state {
      display: flex;
      flex-direction: column;
      align-items: center;
      gap: 8px;
      padding: 60px 20px;
      color: var(--color-text-muted);
    }

    .empty-icon { font-size: 2.5rem; }

    .empty-title {
      font-size: 1rem;
      font-weight: 500;
      color: var(--color-text-secondary);
    }

    .empty-hint { font-size: 0.85rem; }

    /* ── File cards grid ───────────────────────── */
    .file-grid {
      display: grid;
      grid-template-columns: repeat(auto-fill, minmax(280px, 1fr));
      gap: 12px;
    }

    .file-card {
      display: flex;
      flex-direction: column;
      padding: 16px;
      background: var(--color-surface);
      border: 1px solid var(--color-border);
      border-radius: var(--radius-md);
      text-decoration: none;
      color: inherit;
      transition: all var(--transition-fast);

      &:hover {
        border-color: var(--color-border-hover);
        background: var(--color-surface-hover);
        transform: translateY(-1px);
        box-shadow: var(--shadow-md);
      }
    }

    .file-card-header {
      display: flex;
      align-items: center;
      justify-content: space-between;
      margin-bottom: 12px;
    }

    .file-icon { font-size: 1.4rem; }

    .file-card-body {
      display: flex;
      flex-direction: column;
      gap: 4px;
    }

    .file-name {
      font-size: 0.9rem;
      font-weight: 500;
      overflow: hidden;
      text-overflow: ellipsis;
      white-space: nowrap;
    }

    .file-meta {
      font-size: 0.75rem;
      color: var(--color-text-muted);
      display: flex;
      align-items: center;
      gap: 6px;
    }

    .dot { opacity: 0.4; }

    /* ── PACS download ────────────────────────── */
    .pacs-section {
      background: var(--color-surface);
      border: 1px solid var(--color-border);
      border-radius: var(--radius-lg);
      padding: 24px;
    }

    .pacs-hint {
      font-size: 0.8rem;
      color: var(--color-text-muted);
      margin-top: 4px;
      margin-bottom: 14px;
    }

    .pacs-form {
      display: flex;
      gap: 10px;
      align-items: center;
    }

    .pacs-input {
      flex: 1;
      padding: 10px 14px;
      font-size: 0.9rem;
      border: 1px solid var(--color-border);
      border-radius: var(--radius-md);
      background: var(--color-bg);
      color: var(--color-text-primary);
      font-family: 'SF Mono', 'Consolas', 'Liberation Mono', monospace;
      outline: none;
      transition: border-color var(--transition-fast);

      &:focus {
        border-color: var(--color-accent);
      }

      &::placeholder {
        color: var(--color-text-muted);
        font-family: inherit;
      }
    }

    .pacs-error {
      font-size: 0.8rem;
      color: var(--color-error);
      margin-top: 10px;
    }

  `],
})
export class DashboardComponent implements OnInit {
  private readonly fileApi = inject(FileApiService);
  private readonly notify = inject(NotificationService);

  readonly files = signal<FileMetadata[]>([]);
  readonly loading = signal(false);
  readonly isDragOver = signal(false);
  readonly uploadQueue = signal<UploadItem[]>([]);

  readonly acceptedExtensions = '.dcm,.dicom,.pdf,.zip,.tar,.tar.gz,.tgz';
  readonly studyUid = signal('');
  readonly pacsDownloading = signal(false);
  readonly pacsError = signal('');

  private readonly maxConcurrentUploads = 3;
  private activeUploads = 0;
  private pendingUploadItems: UploadItem[] = [];

  protected readonly getStatus = getProcessingDisplay;
  protected readonly getIcon = getFileIcon;

  ngOnInit(): void {
    this.refreshFiles();
  }

  refreshFiles(): void {
    this.loading.set(true);
    this.fileApi.listFiles().subscribe({
      next: (data) => {
        this.files.set(data);
        this.loading.set(false);
      },
      error: () => {
        this.notify.error('Failed to load files');
        this.loading.set(false);
      },
    });
  }

  onDragOver(event: DragEvent): void {
    event.preventDefault();
    event.stopPropagation();
    this.isDragOver.set(true);
  }

  onDragLeave(): void {
    this.isDragOver.set(false);
  }

  onDrop(event: DragEvent): void {
    event.preventDefault();
    event.stopPropagation();
    this.isDragOver.set(false);

    const files = event.dataTransfer?.files;
    if (files) {
      this.processFiles(Array.from(files));
    }
  }

  onFilesSelected(event: Event): void {
    const input = event.target as HTMLInputElement;
    if (input.files) {
      this.processFiles(Array.from(input.files));
      input.value = '';
    }
  }

  private processFiles(files: File[]): void {
    const items: UploadItem[] = files.map((f) => ({
      file: f,
      progress: 0,
      status: 'pending' as const,
    }));

    this.uploadQueue.update((q) => [...items, ...q]);
    this.pendingUploadItems.push(...items);
    this.drainUploadQueue();
  }

  private drainUploadQueue(): void {
    while (this.activeUploads < this.maxConcurrentUploads && this.pendingUploadItems.length > 0) {
      const item = this.pendingUploadItems.shift()!;
      this.activeUploads++;
      this.uploadSingleFile(item);
    }
  }

  downloadFromPacs(): void {
    const uid = this.studyUid().trim();
    if (!uid) return;

    this.pacsDownloading.set(true);
    this.pacsError.set('');

    this.fileApi.downloadFromPacs(uid).subscribe({
      next: (blob: Blob) => {
        const url = URL.createObjectURL(blob);
        const anchor = document.createElement('a');
        anchor.href = url;
        anchor.download = uid + '.zip';
        anchor.click();
        URL.revokeObjectURL(url);
        this.pacsDownloading.set(false);
        this.notify.success('Study downloaded from PACS');
      },
      error: (err: any) => {
        this.pacsDownloading.set(false);
        const msg = err?.error?.message || err?.message || 'Study not found in PACS';
        this.pacsError.set(msg);
        this.notify.error(msg);
      },
    });
  }

  private uploadSingleFile(item: UploadItem): void {
    item.status = 'uploading';
    this.uploadQueue.update((q) => [...q]);

    this.fileApi.uploadFile(item.file).subscribe({
      next: (event) => {
        if (event.type === HttpEventType.UploadProgress && event.total) {
          item.progress = Math.round((event.loaded / event.total) * 100);
          this.uploadQueue.update((q) => [...q]);
        }

        if (event.type === HttpEventType.Response) {
          item.status = 'done';
          item.progress = 100;
          this.uploadQueue.update((q) => [...q]);
          this.notify.success(`${item.file.name} uploaded`);
          this.activeUploads--;
          this.drainUploadQueue();
          this.refreshFiles();
        }
      },
      error: (err) => {
        item.status = 'error';
        item.errorMsg = err?.error?.message || 'Upload failed';
        this.uploadQueue.update((q) => [...q]);
        this.notify.error(`Failed to upload ${item.file.name}`);
        this.activeUploads--;
        this.drainUploadQueue();
      },
    });
  }
}
