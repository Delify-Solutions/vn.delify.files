# Bật/tắt phương thức đăng nhập

App **không** hard-code nút đăng nhập. Khi mở màn hình tài khoản, app gọi
`GET /auth/providers` một lần:

- trả về danh sách → app hiện đúng những nút đó (Google, Microsoft, Discord, Telegram);
- trả về rỗng → app hiện "máy chủ chưa cấu hình phương thức nào ngoài email/mật khẩu";
- không gọi được → app hiện "không kết nối được máy chủ" + nút **Thử lại**.

Vì vậy bật/tắt một phương thức = thêm/xoá cặp `*_CLIENT_ID` + `*_CLIENT_SECRET` trên
worker rồi `deploy`. Không cần build lại app, không cần sửa code.

## Bật một phương thức

```bash
cd cloudflare
printf '%s' "<client-id>"     | npx wrangler secret put GOOGLE_CLIENT_ID
printf '%s' "<client-secret>" | npx wrangler secret put GOOGLE_CLIENT_SECRET
npx wrangler deploy
curl -s https://zipfile.delify.vn/auth/providers | jq '.providers[].id'
```

Đăng ký redirect URI ở console của nhà cung cấp:

```
https://zipfile.delify.vn/auth/relay/callback
```

| Provider | Biến | Console |
|---|---|---|
| Google | `GOOGLE_CLIENT_ID`, `GOOGLE_CLIENT_SECRET` | console.cloud.google.com → OAuth client (Web) |
| Microsoft/Outlook | `MICROSOFT_CLIENT_ID`, `MICROSOFT_CLIENT_SECRET`, `MICROSOFT_TENANT` | entra.microsoft.com → App registration |
| Discord | `DISCORD_CLIENT_ID`, `DISCORD_CLIENT_SECRET` | discord.com/developers → OAuth2 |
| Telegram | `TELEGRAM_CLIENT_ID`, `TELEGRAM_CLIENT_SECRET` | @BotFather → Login Widget → Allowed URLs |

Google **không** nhận scheme `delifyfiles://`, nên luồng đi qua relay:

1. app gọi `POST /auth/relay/start` → worker trả URL uỷ quyền của Google;
2. người dùng đăng nhập, Google redirect về `https://zipfile.delify.vn/auth/relay/callback`;
3. worker đổi code → lấy `id_token` → xác thực chữ ký bằng JWKS → tìm/tạo tài khoản
   theo email đã xác minh;
4. worker redirect về `delifyfiles://auth/callback?code=<dùng một lần>&state=…`;
5. app gọi `POST /auth/relay/redeem` để lấy JWT.

Bước 3 quan trọng: **cùng email đã xác minh = cùng tài khoản**, nên đăng nhập Google sau
khi đã tạo tài khoản bằng email/mật khẩu sẽ vào đúng vault cũ. Mã khoá vault vẫn bắt buộc
— đăng nhập không giải mã dữ liệu.

## Tắt một phương thức

```bash
npx wrangler secret delete GOOGLE_CLIENT_ID
npx wrangler secret delete GOOGLE_CLIENT_SECRET
npx wrangler deploy
```

Nút biến mất ở lần mở app kế tiếp. Tài khoản đã liên kết vẫn đăng nhập được bằng
email/mật khẩu (nếu đã đặt) hoặc bằng phương thức khác còn bật.

## Kiểm tra nhanh

```bash
# danh sách đang bật
curl -s https://zipfile.delify.vn/auth/providers | jq -r '.providers[].id'

# thử luồng relay (phải trả URL, không phải 404)
curl -s -X POST https://zipfile.delify.vn/auth/relay/start \
  -H 'Content-Type: application/json' \
  -d '{"provider":"google","appRedirect":"delifyfiles://auth/callback"}' | jq -r '.url'
```

`{"error":"provider_not_configured"}` = chưa có cặp client id/secret, hoặc chưa deploy.
