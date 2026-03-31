import { Injectable } from '@angular/core';
import { HttpClient, HttpEvent, HttpRequest } from '@angular/common/http';
import { Observable } from 'rxjs';
import { environment } from '@env/environment';
import {
  AuditLogEntry,
  FileMetadata,
  UploadResponse,
} from '../models/file-metadata.model';

@Injectable({ providedIn: 'root' })
export class FileApiService {
  private readonly baseUrl = environment.apiBaseUrl;

  constructor(private readonly http: HttpClient) {}

  uploadFile(file: File): Observable<HttpEvent<UploadResponse>> {
    const formData = new FormData();
    formData.append('file', file, file.name);

    const req = new HttpRequest('POST', `${this.baseUrl}/upload`, formData, {
      reportProgress: true,
    });

    return this.http.request<UploadResponse>(req);
  }

  listFiles(): Observable<FileMetadata[]> {
    return this.http.get<FileMetadata[]>(this.baseUrl);
  }

  getFileStatus(fileId: string): Observable<FileMetadata> {
    return this.http.get<FileMetadata>(`${this.baseUrl}/status/${fileId}`);
  }

  getAuditTrail(fileId: string): Observable<AuditLogEntry[]> {
    return this.http.get<AuditLogEntry[]>(
      `${this.baseUrl}/status/${fileId}/audit`
    );
  }

  downloadFile(fileId: string): Observable<Blob> {
    return this.http.get(`${this.baseUrl}/download/${fileId}`, {
      responseType: 'blob',
    });
  }

  downloadFromPacs(studyUid: string): Observable<Blob> {
    const pacsBaseUrl = this.baseUrl.replace('/files', '/pacs');
    return this.http.get(`${pacsBaseUrl}/studies/${studyUid}/download`, {
      responseType: 'blob',
    });
  }
}
