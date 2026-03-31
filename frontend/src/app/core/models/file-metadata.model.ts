export interface FileMetadata {
  fileId: string;
  tenantId: string;
  originalFilename: string;
  contentType: string;
  fileSize: number;
  sha256Hash: string;
  processingStatus: ProcessingStatus;
  scanStatus: ScanStatus;
  transferStatus: TransferStatus;
  pacsObjectKey: string | null;
  retryCount: number;
  errorMessage: string | null;
  uploadedAt: string;
  updatedAt: string;
}

export interface UploadResponse {
  fileId: string;
  tenantId: string;
  originalFilename: string;
  contentType: string;
  fileSize: number;
  processingStatus: string;
  uploadedAt: string;
  message: string;
}

export interface AuditLogEntry {
  id: string;
  fileId: string;
  tenantId: string;
  action: string;
  details: string;
  performedBy: string;
  createdAt: string;
}

export type ProcessingStatus =
  | 'UPLOADED'
  | 'SCANNING'
  | 'SCAN_PASSED'
  | 'SCAN_FAILED'
  | 'TRANSFERRING'
  | 'TRANSFERRED'
  | 'TRANSFER_FAILED';

export type ScanStatus = 'PENDING' | 'CLEAN' | 'INFECTED' | 'SKIPPED' | 'ERROR';

export type TransferStatus = 'PENDING' | 'IN_PROGRESS' | 'COMPLETED' | 'FAILED';
