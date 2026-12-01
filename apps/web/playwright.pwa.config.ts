import { defineConfig, devices } from '@playwright/test'

// PWA 生命周期用独立 loopback HTTP fixture，不依赖 Go / NAS 网关。
export default defineConfig({
  testDir: './tests',
  testMatch: 'pwa-upgrade.spec.ts',
  workers: 1,
  timeout: 60_000,
  use: {
    ...devices['Desktop Chrome'],
    serviceWorkers: 'allow',
    trace: 'retain-on-failure',
    actionTimeout: 10_000,
  },
})
