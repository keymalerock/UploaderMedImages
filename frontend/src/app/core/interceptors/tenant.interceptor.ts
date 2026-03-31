import { HttpInterceptorFn } from '@angular/common/http';
import { environment } from '@env/environment';

export const tenantInterceptor: HttpInterceptorFn = (req, next) => {
  const tenantId = localStorage.getItem('tenantId')?.trim() || environment.defaultTenantId;
  const userId = localStorage.getItem('userId')?.trim() || environment.defaultUserId;
  const authToken = localStorage.getItem('authToken')?.trim();

  const headers: Record<string, string> = {
    'Tenant-Id': tenantId,
    'X-User-ID': userId,
  };

  if (authToken) {
    headers['Authorization'] = `Bearer ${authToken}`;
  } else if (!environment.production) {
    headers['Authorization'] = 'Bearer dev-token';
  }

  const cloned = req.clone({
    setHeaders: headers,
  });

  return next(cloned);
};
