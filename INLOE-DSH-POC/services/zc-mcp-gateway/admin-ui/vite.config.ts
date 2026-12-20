import { defineConfig } from 'vite';
import react from '@vitejs/plugin-react';

// 平台挂载在网关 /admin 路径下，产物资源走 /admin/assets/*。
// 开发期把 /admin 代理到运行中的网关（VITE_GATEWAY 可覆盖）。
export default defineConfig({
  base: '/admin/',
  plugins: [react()],
  build: {
    outDir: 'dist',
    assetsDir: 'assets',
    emptyOutDir: true,
    target: 'es2022',
  },
  server: {
    port: 5173,
    proxy: {
      '/admin/api': {
        target: process.env.VITE_GATEWAY || 'http://127.0.0.1:9000',
        changeOrigin: true,
      },
    },
  },
});