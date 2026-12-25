import { defineConfig } from "vite";
import react from "@vitejs/plugin-react";

/** 開発は vite(5173) → /api だけ 8787 に貼る。ページ自体は vite の SPA fallback で出る */
export default defineConfig({
  plugins: [react()],
  server: {
    port: 5173,
    proxy: { "/api": { target: "http://localhost:8787", changeOrigin: true } },
  },
  build: {
    outDir: "dist",
    emptyOutDir: true,
    /**
     * 実行ファイル build（`bun run build:bin`）だけ**アセット名を固定**する。
     * `bun build --compile` は `import … with { type: "file" }` を書いたファイルだけを内蔵する
     * （`import.meta.glob` は Bun に無いので、ハッシュ名だと import 文をビルド時に生やすことになる）。
     * ここで固定するのは実行ファイル向けの 1 回だけ。通常 build はハッシュ名のまま
     */
    ...(process.env.STABLE_ASSET_NAMES
      ? {
          rollupOptions: {
            output: {
              entryFileNames: "assets/index.js",
              chunkFileNames: "assets/index.js",
              assetFileNames: "assets/index[extname]",
            },
          },
        }
      : {}),
  },
});
