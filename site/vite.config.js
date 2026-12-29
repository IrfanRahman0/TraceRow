import { defineConfig } from 'vite';

export default defineConfig({
  // Every file stays a file of its own. The website's rules do not allow files hidden inside other files.
  build: { assetsInlineLimit: 0 },
  // "npm run dev" shows changes at once and asks the Java server, which must be running too.
  server: { proxy: { '/explain': 'http://localhost:8080', '/results': 'http://localhost:8080', '/tables': 'http://localhost:8080' } },
});
