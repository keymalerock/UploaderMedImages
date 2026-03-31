import { Routes } from '@angular/router';

export const routes: Routes = [
  {
    path: '',
    loadComponent: () =>
      import('./features/dashboard/dashboard.component').then(
        (m) => m.DashboardComponent
      ),
  },
  {
    path: 'files/:id',
    loadComponent: () =>
      import('./features/file-detail/file-detail.component').then(
        (m) => m.FileDetailComponent
      ),
  },
  { path: '**', redirectTo: '' },
];
