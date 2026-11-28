import { defineWorkersConfig, readD1Migrations } from "@cloudflare/vitest-pool-workers/config";
import path from "node:path";

export default defineWorkersConfig(async () => {
  const migrations = await readD1Migrations(path.join(__dirname, "migrations"));
  return {
    test: {
      setupFiles: ["./test/setup.ts"],
      poolOptions: {
        workers: {
          wrangler: { configPath: "./wrangler.toml" },
          // Sequential files: parallel isolated runtimes fight over the same R2
          // SQLite sidecars in Miniflare.
          singleWorker: true,


          miniflare: {
            bindings: {
              TEST_MIGRATIONS: migrations,
              JWT_SECRET: "test-secret-that-is-long-enough-0123456789",
              ADMIN_TOKEN: "test-admin-token",
              PUBLIC_URL: "http://127.0.0.1:8787",
              PAYMENT_SECRET_KEY: "cGF5bWVudHMtdGVzdC1rZXktMzItYnl0ZXMtbGVuISE=",
              FREE_QUOTA_BYTES: "1024",
              PREMIUM_QUOTA_BYTES: "10485760",
              TOKEN_TTL_SECONDS: "3600",
            },
          },
        },
      },
    },
  };
});
