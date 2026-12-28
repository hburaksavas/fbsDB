import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";
import { monacoDompurify } from "./scripts/build/monaco-dompurify.mjs";
import { monacoInterfaceZoom } from "./scripts/build/monaco-interface-zoom.mjs";

export default defineConfig({
  base: "./",
  build: {
    outDir: "dist/client",
    manifest: true,
    rollupOptions: {
      output: {
        manualChunks(id) {
          if (id.includes('/node_modules/react/') || id.includes('/node_modules/react-dom/') || id.includes('/node_modules/scheduler/')) return 'react-vendor';
        },
      },
    },
  },
  optimizeDeps: {
    // Otherwise the scan treats every HTML file in artifacts/ as an entry.
    entries: ["index.html"],
    include: ["react", "react-dom/client"],
  },
  server: {
    host: "127.0.0.1",
    watch: {
      // Test and build output, which grows with every desktop run. Watching
      // .artifacts alone keeps the dev server from ever answering.
      ignored: ["**/.artifacts/**", "**/artifacts/**", "**/.tools/**", "**/.claude/**", "**/dist/**"],
    },
    warmup: {
      clientFiles: ["./src/main.jsx"],
    },
  },
  plugins: [react(), monacoInterfaceZoom(), monacoDompurify()],
});
