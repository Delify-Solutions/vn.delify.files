-- Payment gateways for premium plans (ported from derouter).
--
-- Money rules live in src/payments/*: exact VND, USDT overpayment allowed,
-- underpayment never auto-approves, and every transaction is stored once.

CREATE TABLE IF NOT EXISTS payment_providers (
  id TEXT PRIMARY KEY,
  kind TEXT NOT NULL,                 -- sepay | web2m | binance
  name TEXT NOT NULL,
  config TEXT NOT NULL DEFAULT '{}',  -- non-secret: bank bin, account number, api base
  secrets TEXT NOT NULL DEFAULT '{}', -- AES-GCM encrypted JSON
  is_active INTEGER NOT NULL DEFAULT 1,
  sort_order INTEGER NOT NULL DEFAULT 0,
  poll_interval_seconds INTEGER NOT NULL DEFAULT 60,
  last_polled_at INTEGER,
  last_error TEXT,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_providers_kind ON payment_providers(kind, is_active, sort_order);

CREATE TABLE IF NOT EXISTS payment_orders (
  id TEXT PRIMARY KEY,
  user_id TEXT NOT NULL,
  product_id TEXT NOT NULL,
  method TEXT NOT NULL,               -- vietqr | binance | manual
  payment_code TEXT NOT NULL UNIQUE,
  provider_id TEXT,
  pay_currency TEXT NOT NULL,         -- VND | USDT
  pay_amount INTEGER NOT NULL,        -- đồng for VND; integer USDT for USDT
  period_days INTEGER NOT NULL,
  status TEXT NOT NULL DEFAULT 'pending',
  expires_at INTEGER NOT NULL,
  created_at INTEGER NOT NULL,
  paid_at INTEGER,
  approved_by TEXT,
  transaction_id TEXT
);

CREATE INDEX IF NOT EXISTS idx_orders_user ON payment_orders(user_id, status);
CREATE INDEX IF NOT EXISTS idx_orders_status ON payment_orders(status, expires_at);

CREATE TABLE IF NOT EXISTS payment_transactions (
  id TEXT PRIMARY KEY,
  provider_id TEXT NOT NULL,
  kind TEXT NOT NULL,
  external_id TEXT NOT NULL,
  amount INTEGER NOT NULL,
  currency TEXT NOT NULL,
  content TEXT,
  occurred_at INTEGER,
  received_at INTEGER NOT NULL,
  via TEXT NOT NULL,                  -- webhook | poll
  raw TEXT NOT NULL DEFAULT '{}',
  status TEXT NOT NULL,               -- matched | needs_review
  reason TEXT,
  order_id TEXT,
  UNIQUE (provider_id, external_id)
);

CREATE INDEX IF NOT EXISTS idx_tx_status ON payment_transactions(status, received_at DESC);

CREATE INDEX IF NOT EXISTS idx_config_payment ON config(key) WHERE key LIKE 'pay:%';
