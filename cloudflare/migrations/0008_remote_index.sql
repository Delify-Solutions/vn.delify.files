-- Hash/metadata index for remote listings (Telegram Saved Messages first).
-- Files stay on the provider; this table only mirrors what they contain so another
-- device can paint the list before the provider answers.
CREATE TABLE IF NOT EXISTS remote_index (
  user_id TEXT NOT NULL,
  connection_id TEXT NOT NULL,
  prefix TEXT NOT NULL DEFAULT '',
  key TEXT NOT NULL,
  name TEXT NOT NULL,
  is_dir INTEGER NOT NULL DEFAULT 0,
  size INTEGER NOT NULL DEFAULT 0,
  message_id INTEGER,
  sha256 TEXT,
  deleted INTEGER NOT NULL DEFAULT 0,
  updated_at INTEGER NOT NULL,
  PRIMARY KEY (user_id, connection_id, prefix, key)
);

CREATE INDEX IF NOT EXISTS idx_remote_index_cursor
  ON remote_index (user_id, connection_id, prefix, updated_at);
