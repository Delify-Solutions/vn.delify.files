-- OAuth clients configured from the dashboard instead of `wrangler secret put`.
-- Secrets are AES-GCM encrypted with PAYMENT_SECRET_KEY and never returned by the API.
-- Environment variables still work and are used as the fallback when a row is absent.

CREATE TABLE IF NOT EXISTS oauth_providers (
  id TEXT PRIMARY KEY,              -- google | microsoft | discord | telegram
  client_id TEXT NOT NULL,
  client_secret TEXT NOT NULL,      -- encrypted
  is_active INTEGER NOT NULL DEFAULT 1,
  updated_at INTEGER NOT NULL
);
