-- Dual pricing: VND for bank transfer, USD for Binance USDT.
-- Existing rows keep USDT off (0) until an admin sets a price.
ALTER TABLE products ADD COLUMN price_usdt REAL NOT NULL DEFAULT 0;
