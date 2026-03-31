import { ProcessingStatus, ScanStatus, TransferStatus } from '@core/models/file-metadata.model';

export interface StatusDisplay {
  label: string;
  badgeClass: string;
  icon: string;
}

const PROCESSING_MAP: Record<ProcessingStatus, StatusDisplay> = {
  UPLOADED: { label: 'Uploaded', badgeClass: 'badge-info', icon: '↑' },
  SCANNING: { label: 'Scanning', badgeClass: 'badge-warning', icon: '⟳' },
  SCAN_PASSED: { label: 'Scan OK', badgeClass: 'badge-success', icon: '✓' },
  SCAN_FAILED: { label: 'Scan Failed', badgeClass: 'badge-error', icon: '✕' },
  TRANSFERRING: { label: 'Transferring', badgeClass: 'badge-warning', icon: '⟳' },
  TRANSFERRED: { label: 'Completed', badgeClass: 'badge-success', icon: '✓' },
  TRANSFER_FAILED: { label: 'Transfer Failed', badgeClass: 'badge-error', icon: '✕' },
};

const SCAN_MAP: Record<ScanStatus, StatusDisplay> = {
  PENDING: { label: 'Pending', badgeClass: 'badge-neutral', icon: '…' },
  CLEAN: { label: 'Clean', badgeClass: 'badge-success', icon: '✓' },
  INFECTED: { label: 'Infected', badgeClass: 'badge-error', icon: '⚠' },
  SKIPPED: { label: 'Skipped', badgeClass: 'badge-neutral', icon: '—' },
  ERROR: { label: 'Error', badgeClass: 'badge-error', icon: '✕' },
};

const TRANSFER_MAP: Record<TransferStatus, StatusDisplay> = {
  PENDING: { label: 'Pending', badgeClass: 'badge-neutral', icon: '…' },
  IN_PROGRESS: { label: 'In Progress', badgeClass: 'badge-warning', icon: '⟳' },
  COMPLETED: { label: 'Completed', badgeClass: 'badge-success', icon: '✓' },
  FAILED: { label: 'Failed', badgeClass: 'badge-error', icon: '✕' },
};

export function getProcessingDisplay(status: ProcessingStatus): StatusDisplay {
  return PROCESSING_MAP[status] ?? { label: status, badgeClass: 'badge-neutral', icon: '?' };
}

export function getScanDisplay(status: ScanStatus): StatusDisplay {
  return SCAN_MAP[status] ?? { label: status, badgeClass: 'badge-neutral', icon: '?' };
}

export function getTransferDisplay(status: TransferStatus): StatusDisplay {
  return TRANSFER_MAP[status] ?? { label: status, badgeClass: 'badge-neutral', icon: '?' };
}

export function getFileIcon(contentType: string): string {
  if (contentType?.includes('dicom') || contentType?.includes('octet-stream')) return '🏥';
  if (contentType?.includes('pdf')) return '📄';
  if (contentType?.includes('zip')) return '📦';
  if (contentType?.includes('tar') || contentType?.includes('gzip')) return '📦';
  return '📎';
}
