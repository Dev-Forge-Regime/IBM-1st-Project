import { defineConfig, loadEnv } from 'vite';
import react from '@vitejs/plugin-react';

export default defineConfig(({ mode }) => {
  const env = loadEnv(mode, process.cwd(), '');
  const proxyTarget = env.FRONTEND_PROXY_TARGET;

  return {
    plugins: [
      react({
        include: /\.[jt]sx?$/,
      }),
    ],
    // Expose only the explicit public settings below.
    envPrefix: [],
    define: {
      'process.env.REACT_APP_BACKEND_BASE_URL': JSON.stringify(
        env.VITE_BACKEND_BASE_URL ?? env.REACT_APP_BACKEND_BASE_URL ?? '/api'
      ),
      'process.env.REACT_APP_KAKAO_MAP_KEY': JSON.stringify(
        env.VITE_KAKAO_MAP_KEY ?? env.REACT_APP_KAKAO_MAP_KEY ?? ''
      ),
    },
    server: {
      port: Number(env.FRONTEND_PORT || 3000),
      proxy: proxyTarget
        ? {
            '/api': {
              target: proxyTarget,
              changeOrigin: true,
              ws: true,
            },
          }
        : undefined,
    },
    preview: {
      port: Number(env.FRONTEND_PREVIEW_PORT || 4173),
    },
    test: {
      environment: 'jsdom',
      globals: true,
      setupFiles: './src/setupTests.js',
      include: ['src/**/*.{test,spec}.{js,jsx,ts,tsx}'],
    },
  };
});
