import { defineConfig } from '@playwright/test';

// BrowserCheck.java starts the website, sets TRACEROW_URL and runs these tests.
export default defineConfig({
  testDir: 'tests',
  forbidOnly: true,
  reporter: 'list',
  use: {
    baseURL: process.env.TRACEROW_URL,
    // Edge comes with Windows, and Chrome is already on GitHub's computers, so no browser is downloaded.
    channel: process.platform === 'win32' ? 'msedge' : 'chrome',
    permissions: ['clipboard-read', 'clipboard-write'],
  },
  projects: [
    { name: 'computer', use: { viewport: { width: 1440, height: 900 } } },
    { name: 'phone', use: { viewport: { width: 390, height: 844 }, hasTouch: true, isMobile: true } },
  ],
});
