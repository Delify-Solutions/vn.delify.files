import { applyD1Migrations, env } from "cloudflare:test";
import { beforeAll } from "vitest";

/**
 * Shared storage means one database for the whole run, so the state other suites must
 * not inherit (accounts, providers, OAuth clients, ads) is cleared once, before the
 * first test. Each file still clears the tables it writes in its own beforeEach.
 */
beforeAll(async () => {
  await applyD1Migrations(env.DB, env.TEST_MIGRATIONS);
  for (const table of [
    "users",
    "devices",
    "objects",
    "identities",
    "admin_users",
    "admin_codes",
    "admin_failures",
    "oauth_providers",
    "ad_campaigns",
    "ad_daily",
    "payment_providers",
    "payment_orders",
    "payment_transactions",
    "redeem_codes",
    "email_log",
    "config",
  ]) {
    await env.DB.prepare(`DELETE FROM ${table}`).run().catch(() => undefined);
  }
});
