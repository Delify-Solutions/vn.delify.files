import { cors } from "hono/cors";
import { HTTPException } from "hono/http-exception";
import { Hono } from "hono";
import { intEnv, nowMs, type Env } from "./types";
import { registerAuthRoutes } from "./routes/auth";
import { registerSyncRoutes } from "./routes/sync";
import { registerBillingRoutes } from "./routes/billing";
import { registerRelayRoutes } from "./routes/relay";
import { registerConfigRoutes } from "./routes/config";
import type { App } from "./session";

export type { App };

export function createApp(): App {
  const app: App = new Hono();

  app.use(
    "*",
    cors({
      origin: "*",
      allowHeaders: ["Authorization", "Content-Type", "If-Match", "X-Vault-Salt"],
      allowMethods: ["GET", "POST", "PUT", "DELETE", "OPTIONS"],
    }),
  );

  app.get("/health", (c) => c.json({ status: "ok" }));

  // The admin dashboard is a static asset; the API lives under /auth, /sync, /billing,
  // /admin and /config, so anything else can fall through to ASSETS.
  app.get("/admin-ui", (c) => {
    const assets = c.env.ASSETS;
    if (!assets) return c.json({ error: "assets_not_configured" }, 404);
    return assets.fetch(new URL("/admin.html", c.req.url));
  });

  registerAuthRoutes(app);
  registerSyncRoutes(app);
  registerRelayRoutes(app);
  registerBillingRoutes(app);
  registerConfigRoutes(app);

  app.onError((err, c) => {
    if (err instanceof HTTPException) return c.json({ error: err.message }, err.status);
    console.error("unhandled", err);
    return c.json({ error: "internal_error" }, 500);
  });

  return app;
}

const app = createApp();

export default {
  fetch: app.fetch,
  /** Expires paid premium plans whose period ended, then downgrades their quota. */
  async scheduled(_event: ScheduledController, env: Env): Promise<void> {
    await env.DB.prepare(
      "UPDATE users SET plan = 'free', quota_bytes = ? WHERE plan = 'premium' AND plan_expires_at IS NOT NULL AND plan_expires_at <= ?",
    )
      .bind(intEnv(env.FREE_QUOTA_BYTES, 50 * 1024 * 1024), nowMs())
      .run();
  },
} satisfies ExportedHandler<Env>;
