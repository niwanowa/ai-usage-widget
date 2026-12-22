import { cloudflareTest } from "@cloudflare/vitest-plugin";
import { defineConfig } from "vitest/config";

export default defineConfig({
  plugins: [
    cloudflareTest({
      wrangler: { configPath: "./wrangler.jsonc" },
      miniflare: {
        // テスト専用の偽の鍵
        bindings: {
          PC_WRITE_KEY: "test-only-pc-".padEnd(40, "p"),
          MUSE_WRITE_KEY: "test-only-muse-".padEnd(40, "m"),
          READ_KEY: "test-only-read-".padEnd(40, "r"),
        },
      },
    }),
  ],
});
