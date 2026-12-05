import { RenderMode, ServerRoute } from '@angular/ssr';

export const serverRoutes: ServerRoute[] = [
  // Firebase Auth resuelve la sesión y los permisos en el navegador.
  // Prerenderizar estas rutas devuelve el redireccionamiento de un usuario anónimo al recargar.
  { path: 'admin', renderMode: RenderMode.Client },
  { path: 'cliente', renderMode: RenderMode.Client },
  { path: 'supervisor', renderMode: RenderMode.Client },
  { path: 'repartidor', renderMode: RenderMode.Client },
  {
    path: '**',
    renderMode: RenderMode.Prerender
  }
];
