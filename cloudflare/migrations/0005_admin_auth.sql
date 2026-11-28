-- Admin accounts by email + password, and an email log for outbound/inbound mail.
--
-- Admin login is separate from customer accounts: an admin never has a vault, and a
-- customer can never gain admin rights by editing their own row.

CREATE TABLE IF NOT EXISTS admin_users (
  id TEXT PRIMARY KEY,
  email TEXT NOT NULL UNIQUE,
  password_hash TEXT NOT NULL,
  created_at INTEGER NOT NULL,
  last_login_at INTEGER
);

-- One-time codes for password reset. Stored hashed so a database read cannot be replayed.
CREATE TABLE IF NOT EXISTS admin_codes (
  id TEXT PRIMARY KEY,
  admin_id TEXT NOT NULL,
  code_hash TEXT NOT NULL,
  purpose TEXT NOT NULL DEFAULT 'reset',
  expires_at INTEGER NOT NULL,
  used_at INTEGER,
  created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_admin_codes_admin ON admin_codes(admin_id, purpose);

CREATE TABLE IF NOT EXISTS email_log (
  id TEXT PRIMARY KEY,
  direction TEXT NOT NULL,          -- out | in
  from_addr TEXT,
  to_addr TEXT,
  subject TEXT,
  body TEXT,
  status TEXT NOT NULL,             -- sent | failed | received
  error TEXT,
  created_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_email_created ON email_log(created_at DESC);

-- Failed admin logins, for lockout. Keyed by email.
CREATE TABLE IF NOT EXISTS admin_failures (
  email TEXT PRIMARY KEY,
  count INTEGER NOT NULL DEFAULT 0,
  first_at INTEGER NOT NULL,
  last_at INTEGER NOT NULL
);
