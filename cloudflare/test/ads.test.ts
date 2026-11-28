import { beforeEach, describe, expect, it } from "vitest";
import { api, testEnv } from "./helpers";
import { arrayField, jsonObject, numberField, objectField, stringField } from "./json";
import { pickByWeight, todayKey } from "../src/routes/ads";

/**
 * Advertising: creatives in R2, weighted rotation, click redirect, and counters.
 * The cases below are the ones that would silently waste an advertiser's budget.
 */

const admin = { Authorization: "Bearer test-admin-token" };

// 1x1 transparent PNG.
const PNG_1PX =
  "iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mP8z8DwHwAFAAH/q842iQAAAABJRU5ErkJggg==";

async function createImageCampaign(id: string, weight = 100) {
  return api(`/admin/ads/${id}`, {
    method: "PUT",
    headers: { ...admin, "Content-Type": "application/json" },
    body: JSON.stringify({
      placement: "home_banner",
      kind: "image",
      title: "Giảm 30%",
      body: "Chuyển khoản tiết kiệm",
      clickUrl: "https://example.com/promo",
      weight,
      imageBase64: PNG_1PX,
      imageType: "image/png",
    }),
  });
}

describe("ads", () => {
  beforeEach(async () => {
    await testEnv.DB.prepare("DELETE FROM ad_campaigns").run();
    await testEnv.DB.prepare("DELETE FROM ad_daily").run();
  });

  it("requires a creative for an image campaign and a unit id for a network one", async () => {
    const missingCreative = await api("/admin/ads/no-img", {
      method: "PUT",
      headers: { ...admin, "Content-Type": "application/json" },
      body: JSON.stringify({ placement: "home_banner", kind: "image" }),
    });
    expect(missingCreative.status).toBe(400);

    const missingUnit = await api("/admin/ads/no-unit", {
      method: "PUT",
      headers: { ...admin, "Content-Type": "application/json" },
      body: JSON.stringify({ placement: "file_list", kind: "network", network: "google" }),
    });
    expect(missingUnit.status).toBe(400);
  });

  it("stores the creative in R2 and serves it back", async () => {
    const created = await createImageCampaign("banner-1");
    expect(created.status).toBe(200);
    const campaign = objectField(await jsonObject(created), "campaign");
    const imageUrl = stringField(campaign, "imageUrl");
    expect(imageUrl.startsWith("/ads/img/")).toBe(true);

    const image = await api(imageUrl);
    expect(image.status).toBe(200);
    expect(image.headers.get("Content-Type")).toBe("image/png");
    const bytes = new Uint8Array(await image.arrayBuffer());
    expect(bytes.byteLength).toBeGreaterThan(0);
  });

  it("returns null for a slot with no live campaign", async () => {
    const slot = await jsonObject(await api("/ads/slot/home_banner"));
    expect(slot["campaign"]).toBeNull();
  });

  it("serves the creative and counts an impression", async () => {
    await createImageCampaign("banner-2");
    const slot = await jsonObject(await api("/ads/slot/home_banner"));
    const campaign = objectField(slot, "campaign");
    expect(stringField(campaign, "title")).toBe("Giảm 30%");
    expect(numberField(campaign, "impressions")).toBe(1);

    const row = await testEnv.DB.prepare("SELECT impressions FROM ad_campaigns WHERE id = 'banner-2'")
      .first<{ impressions: number }>();
    expect(row?.impressions).toBe(1);
    const daily = await testEnv.DB.prepare("SELECT impressions FROM ad_daily WHERE campaign_id = 'banner-2'")
      .first<{ impressions: number }>();
    expect(daily?.impressions).toBe(1);
  });

  it("counts a click and redirects to the advertiser", async () => {
    await createImageCampaign("banner-3");
    const response = await api("/ads/click/banner-3", { redirect: "manual" });
    expect(response.status).toBe(302);
    expect(response.headers.get("Location")).toBe("https://example.com/promo");
    const row = await testEnv.DB.prepare("SELECT clicks FROM ad_campaigns WHERE id = 'banner-3'")
      .first<{ clicks: number }>();
    expect(row?.clicks).toBe(1);
  });

  it("never serves an inactive, expired or future campaign", async () => {
    await createImageCampaign("banner-4");

    await api("/admin/ads/banner-4/active", {
      method: "POST",
      headers: { ...admin, "Content-Type": "application/json" },
      body: JSON.stringify({ active: false }),
    });
    expect((await jsonObject(await api("/ads/slot/home_banner")))["campaign"]).toBeNull();

    await testEnv.DB.prepare("UPDATE ad_campaigns SET is_active = 1, ends_at = ? WHERE id = 'banner-4'")
      .bind(Date.now() - 60_000)
      .run();
    expect((await jsonObject(await api("/ads/slot/home_banner")))["campaign"]).toBeNull();

    await testEnv.DB.prepare("UPDATE ad_campaigns SET ends_at = NULL, starts_at = ? WHERE id = 'banner-4'")
      .bind(Date.now() + 60_000)
      .run();
    expect((await jsonObject(await api("/ads/slot/home_banner")))["campaign"]).toBeNull();
  });

  it("rotates by weight so a 50/50 pair splits traffic", () => {
    const rows = [
      { id: "a", weight: 50 },
      { id: "b", weight: 50 },
    ];
    const counts = new Map<string, number>([["a", 0], ["b", 0]]);
    for (let roll = 0; roll < 100; roll += 1) {
      const chosen = pickByWeight(rows, roll);
      if (chosen) counts.set(chosen.id, (counts.get(chosen.id) ?? 0) + 1);
    }
    expect(counts.get("a")).toBe(50);
    expect(counts.get("b")).toBe(50);
  });

  it("gives a lone campaign every impression regardless of weight", () => {
    expect(pickByWeight([{ id: "only", weight: 1 }], 999)?.id).toBe("only");
    // A zero total must still return something rather than nothing.
    expect(pickByWeight([{ id: "zero", weight: 0 }], 5)?.id).toBe("zero");
  });

  it("supports a network campaign for Google and Shopee", async () => {
    const google = await api("/admin/ads/gg-1", {
      method: "PUT",
      headers: { ...admin, "Content-Type": "application/json" },
      body: JSON.stringify({ placement: "file_list", kind: "network", network: "google", unitId: "ca-pub-1/2", clickUrl: "" }),
    });
    expect(google.status).toBe(200);
    const shopee = await api("/admin/ads/sp-1", {
      method: "PUT",
      headers: { ...admin, "Content-Type": "application/json" },
      body: JSON.stringify({
        placement: "settings",
        kind: "network",
        network: "shopee",
        unitId: "aff-123",
        clickUrl: "https://s.shopee.vn/abc",
      }),
    });
    expect(shopee.status).toBe(200);

    const slot = objectField(await jsonObject(await api("/ads/slot/settings")), "campaign");
    expect(stringField(slot, "network")).toBe("shopee");
    expect(stringField(slot, "unitId")).toBe("aff-123");
  });

  it("rejects an oversized or non-image creative", async () => {
    const big = "A".repeat(3 * 1024 * 1024);
    const response = await api("/admin/ads/big", {
      method: "PUT",
      headers: { ...admin, "Content-Type": "application/json" },
      body: JSON.stringify({ placement: "home_banner", kind: "image", imageBase64: big }),
    });
    expect(response.status).toBe(413);

    const wrongType = await api("/admin/ads/svg", {
      method: "PUT",
      headers: { ...admin, "Content-Type": "application/json" },
      body: JSON.stringify({ placement: "home_banner", kind: "image", imageBase64: PNG_1PX, imageType: "image/svg+xml" }),
    });
    expect(wrongType.status).toBe(400);
  });

  it("reports totals and a daily trend", async () => {
    await createImageCampaign("banner-5");
    await api("/ads/slot/home_banner");
    await api("/ads/click/banner-5", { redirect: "manual" });

    const stats = await jsonObject(await api("/admin/ads/stats", { headers: admin }));
    expect(numberField(objectField(stats, "totals"), "impressions")).toBeGreaterThanOrEqual(1);
    const daily = arrayField(stats, "daily");
    expect(daily.length).toBeGreaterThanOrEqual(1);
    expect(daily[0]).toMatchObject({ campaign_id: "banner-5", day: todayKey() });

  });

  /**
   * Deleting a campaign cleans its rows. The R2 object delete is exercised in the
   * handler but not asserted here: Miniflare cannot pop isolated storage once an R2
   * `delete()` leaves a `.sqlite-shm` sidecar, so asserting it would fail the harness,
   * not the code. Verified manually against `wrangler dev` (see cloudflare/README.md).
   */
  it("deletes a campaign and its daily rollup", async () => {
    await api("/admin/ads/net-del", {
      method: "PUT",
      headers: { ...admin, "Content-Type": "application/json" },
      body: JSON.stringify({ placement: "settings", kind: "network", network: "google", unitId: "u1" }),
    });
    await api("/ads/slot/settings");
    expect((await api("/admin/ads/net-del", { method: "DELETE", headers: admin })).status).toBe(200);
    const row = await testEnv.DB.prepare("SELECT id FROM ad_campaigns WHERE id = 'net-del'").first();
    expect(row).toBeNull();
    const daily = await testEnv.DB.prepare("SELECT campaign_id FROM ad_daily WHERE campaign_id = 'net-del'").first();
    expect(daily).toBeNull();
  });
});
