-- Advertising: self-serve campaigns with images in R2, third-party network tags,
-- and impression/click tracking.
--
-- A campaign is either `image` (we host the creative in R2 and redirect on click) or
-- `network` (Google AdSense/AdMob, Shopee affiliate, or a custom tag) where the client
-- renders the network unit and we only track the slot request.

CREATE TABLE IF NOT EXISTS ad_campaigns (
  id TEXT PRIMARY KEY,
  placement TEXT NOT NULL,            -- home_banner | file_list | settings | pre_unlock
  kind TEXT NOT NULL DEFAULT 'image', -- image | network
  network TEXT,                       -- google | shopee | custom (kind=network)
  unit_id TEXT,                       -- ad unit / affiliate id for the network
  title TEXT NOT NULL DEFAULT '',
  body TEXT NOT NULL DEFAULT '',
  image_key TEXT,                     -- R2 object key for kind=image
  click_url TEXT,
  weight INTEGER NOT NULL DEFAULT 100,
  is_active INTEGER NOT NULL DEFAULT 1,
  starts_at INTEGER,
  ends_at INTEGER,
  impressions INTEGER NOT NULL DEFAULT 0,
  clicks INTEGER NOT NULL DEFAULT 0,
  created_at INTEGER NOT NULL,
  updated_at INTEGER NOT NULL
);

CREATE INDEX IF NOT EXISTS idx_ads_placement ON ad_campaigns(placement, is_active);

-- Daily rollup so the dashboard can show a trend without scanning every event.
CREATE TABLE IF NOT EXISTS ad_daily (
  campaign_id TEXT NOT NULL,
  day TEXT NOT NULL,                  -- YYYY-MM-DD (UTC)
  impressions INTEGER NOT NULL DEFAULT 0,
  clicks INTEGER NOT NULL DEFAULT 0,
  PRIMARY KEY (campaign_id, day)
);
