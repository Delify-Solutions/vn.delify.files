import type { Env } from "./types";
import { nowMs } from "./types";

/**
 * Outbound email through Cloudflare Email Routing's `send_email` binding.
 *
 * The binding is optional (`EMAIL`): a deployment without it still works, the admin just
 * sees "email not configured" instead of a silent no-op. Every attempt is logged so a
 * missing verification mail is diagnosable from the dashboard.
 *
 * `from` must be an address on a zone where Email Routing is active and verified.
 */

export interface MailParams {
  to: string;
  subject: string;
  text: string;
  html?: string;
  from?: string;
}

export interface MailResult {
  sent: boolean;
  error?: string;
}

export function mailFrom(env: Env): string {
  return env.MAIL_FROM || "contact@delify.vn";
}

export async function sendMail(env: Env, params: MailParams): Promise<MailResult> {
  const from = params.from ?? mailFrom(env);
  const id = crypto.randomUUID();
  const now = nowMs();

  if (!env.EMAIL) {
    await logEmail(env, {
      id,
      direction: "out",
      from,
      to: params.to,
      subject: params.subject,
      body: params.text,
      status: "failed",
      error: "EMAIL binding not configured",
      now,
    });
    return { sent: false, error: "email_not_configured" };
  }

  try {
    // The binding accepts a raw MIME message.
    const mime = buildMime({ from, to: params.to, subject: params.subject, text: params.text, html: params.html });
    await env.EMAIL.send({
      to: params.to,
      from,
      subject: params.subject,
      text: params.text,
      html: params.html,
      raw: new Response(mime),
    });
    await logEmail(env, {
      id,
      direction: "out",
      from,
      to: params.to,
      subject: params.subject,
      body: params.text,
      status: "sent",
      now,
    });
    return { sent: true };
  } catch (error) {
    const message = error instanceof Error ? error.message : String(error);
    await logEmail(env, {
      id,
      direction: "out",
      from,
      to: params.to,
      subject: params.subject,
      body: params.text,
      status: "failed",
      error: message.slice(0, 500),
      now,
    });
    return { sent: false, error: message };
  }
}

/** Records an inbound message delivered to the worker by Email Routing. */
export async function logInbound(env: Env, from: string, to: string, subject: string, body: string): Promise<void> {
  await logEmail(env, {
    id: crypto.randomUUID(),
    direction: "in",
    from,
    to,
    subject,
    body,
    status: "received",
    now: nowMs(),
  });
}

interface LogRow {
  id: string;
  direction: string;
  from: string;
  to: string;
  subject: string;
  body: string;
  status: string;
  error?: string;
  now: number;
}

async function logEmail(env: Env, row: LogRow): Promise<void> {
  await env.DB.prepare(
    "INSERT INTO email_log (id, direction, from_addr, to_addr, subject, body, status, error, created_at) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?)",
  )
    .bind(row.id, row.direction, row.from, row.to, row.subject, row.body.slice(0, 20_000), row.status, row.error ?? null, row.now)
    .run();
}

/** Minimal MIME builder; the binding also takes the structured fields. */
function buildMime(params: { from: string; to: string; subject: string; text: string; html?: string }): string {
  const boundary = `b_${crypto.randomUUID().replace(/-/g, "")}`;
  const lines = [
    `From: DeFiles <${params.from}>`,
    `To: <${params.to}>`,
    `Subject: ${params.subject}`,
    "MIME-Version: 1.0",
    `Content-Type: multipart/alternative; boundary="${boundary}"`,
    "",
    `--${boundary}`,
    "Content-Type: text/plain; charset=utf-8",
    "",
    params.text,
    "",
  ];
  if (params.html) {
    lines.push(`--${boundary}`, "Content-Type: text/html; charset=utf-8", "", params.html, "");
  }
  lines.push(`--${boundary}--`, "");
  return lines.join("\r\n");
}

/** Reset-code mail body in Vietnamese, matching the app's tone. */
export function resetMail(code: string, expiresMinutes: number): { subject: string; text: string; html: string } {
  const subject = "DeFiles — mã đặt lại mật khẩu quản trị";
  const text = [
    "Xin chào,",
    "",
    `Mã đặt lại mật khẩu quản trị của bạn là: ${code}`,
    "",
    `Mã hết hạn sau ${expiresMinutes} phút và chỉ dùng được một lần.`,
    "Nếu bạn không yêu cầu, hãy bỏ qua email này — mật khẩu hiện tại vẫn an toàn.",
    "",
    "DeFiles · Delify Solutions · delify.vn",
  ].join("\n");
  const html = `<div style="font-family:system-ui;line-height:1.55">
<p>Xin chào,</p>
<p>Mã đặt lại mật khẩu quản trị của bạn là:</p>
<p style="font:600 26px ui-monospace,monospace;letter-spacing:6px">${code}</p>
<p>Mã hết hạn sau ${expiresMinutes} phút và chỉ dùng được một lần.</p>
<p style="color:#666">Nếu bạn không yêu cầu, hãy bỏ qua email này — mật khẩu hiện tại vẫn an toàn.</p>
<p style="color:#999;font-size:13px">DeFiles · Delify Solutions · delify.vn</p></div>`;
  return { subject, text, html };
}
