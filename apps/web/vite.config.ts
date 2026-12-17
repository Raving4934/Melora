import { registerSourceUpdates } from './source-update-middleware.ts'
import { defineConfig } from 'vitest/config'
import react from '@vitejs/plugin-react'
import { registerPlaylistSort } from './playlist-sort.ts'
import { registerBookLibrary } from './book-library.ts'
import { readFileSync } from 'node:fs'
import { fileURLToPath } from 'node:url'

const rootPackage = JSON.parse(
  readFileSync(fileURLToPath(new URL('../../package.json', import.meta.url)), 'utf8'),
) as { version: string }

export default defineConfig({
  plugins: [
    react(),
    {
      name: 'melora-source-updates',
      configureServer: registerSourceUpdates,
      configurePreviewServer: registerSourceUpdates,
    },
    {
      name: 'melora-book-library',
      configureServer: registerBookLibrary,
      configurePreviewServer: registerBookLibrary,
    },
    {
      name: 'melora-playlist-sort',
      configureServer: registerPlaylistSort,
      configurePreviewServer: registerPlaylistSort,
    },
  ],
  base: './',
  define: { __MELORA_VERSION__: JSON.stringify(rootPackage.version) },
  // 主导航同步可用，框架依赖单独缓存，更新页面样式不必重下框架。
  build: {
    rolldownOptions: {
      output: {
        codeSplitting: { groups: [{ name: 'vendor', test: /[\\/]node_modules[\\/]/ }] },
      },
    },
  },
  server: {
    port: Number(process.env.MELORA_WEB_PORT) || 5173,
    strictPort: true,
    proxy: { '/api': { target: 'http://127.0.0.1:3780', changeOrigin: false } },
  },
  test: {
    environment: 'jsdom',
    setupFiles: ['./src/test-setup.ts'],
    include: ['src/**/*.test.{ts,tsx}'],
    restoreMocks: true,
  },
})
