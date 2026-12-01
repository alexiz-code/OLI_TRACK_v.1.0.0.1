import { defineConfig, devices } from '@playwright/test';

export default defineConfig({
  testDir: './tests/e2e',
  fullyParallel: false,
  forbidOnly: Boolean(process.env.CI),
  retries: 0,
  workers: 1,
  reporter: [['list']],
  use: {
    baseURL: process.env.OLITRACK_WEB_ORIGIN ?? 'http://127.0.0.1:4200',
    permissions: ['geolocation'],
    geolocation: { latitude: -13.1588, longitude: -74.2239 },
    ...devices['Desktop Chrome'],
    headless: true,
    trace: 'retain-on-failure',
    screenshot: 'only-on-failure',
  },
});
