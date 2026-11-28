-- Default premium products; editable from the admin dashboard.
INSERT OR REPLACE INTO products (id, title, description, price_vnd, period_days, benefits, active, sort_order, updated_at)
VALUES
  ('premium-month', 'Premium 1 tháng', 'Đồng bộ điện thoại ↔ máy tính ↔ web, 2 GB lưu trữ.',
   49000, 30, '["Đồng bộ giữa điện thoại, máy tính và web","2 GB lưu trữ","Không quảng cáo"]', 1, 1, 0),
  ('premium-year', 'Premium 1 năm', 'Tiết kiệm 32% so với gói tháng.',
   399000, 365, '["Đồng bộ giữa điện thoại, máy tính và web","2 GB lưu trữ","Không quảng cáo","Ưu tiên hỗ trợ"]', 1, 2, 0);
