import { describe, expect, it } from "vitest";
import { CODE_ALPHABET, extractCandidateCodes, generatePaymentCode, isValidPrefix } from "../src/payments/codes";
import { amountSatisfies, formatUsdt, formatVnd, parseUsdtToMicro, parseVnd } from "../src/payments/amounts";
import { normalizeBinance, normalizeSepay, normalizeWeb2m } from "../src/payments/providers";

/**
 * Ported from derouter's payment unit tests. These are the rules that decide whether
 * somebody's money becomes a plan, so every case below is a real failure mode.
 */

describe("payment codes", () => {
  it("has no ambiguous characters", () => {
    expect(CODE_ALPHABET).not.toMatch(/[01ILO]/);
  });

  it("generates prefix + 8 characters", () => {
    const code = generatePaymentCode("DF");
    expect(code).toMatch(/^DF[ABCDEFGHJKMNPQRSTUVWXYZ23456789]{8}$/);
    expect(code).toHaveLength(10);
  });

  it("rejects bad prefixes and falls back to the default", () => {
    expect(isValidPrefix("DF")).toBe(true);
    expect(isValidPrefix("D")).toBe(false);
    expect(isValidPrefix("D1")).toBe(false);
    expect(isValidPrefix("TOOLONG")).toBe(false);
    expect(generatePaymentCode("d1")).toMatch(/^DF/);
  });

  it("finds a code typed with spaces or wrapped by the bank", () => {
    const code = "DF7K3Q9MZ4";
    expect(extractCandidateCodes(`CK ${code} GD 123`, "DF")).toEqual([code]);
    expect(extractCandidateCodes("CK DF7K 3Q9M Z4 GD 123", "DF")).toEqual([code]);
    // A memo without the prefix can never produce a candidate.
    expect(extractCandidateCodes("7K3Q9MZ4", "DF")).toEqual([]);
  });

  it("does not mistake a shorter token for a code", () => {
    expect(extractCandidateCodes("CK DF7K3Q9MZ", "DF")).toEqual([]);
  });

  it("ignores accented Vietnamese text glued to the code", () => {
    const code = "DF7K3Q9MZ4";
    expect(extractCandidateCodes(`Chuyển Đ${code} khoản`, "DF")).toEqual([code]);
  });
});

describe("money", () => {
  it("parses VND from integers and formatted strings", () => {
    expect(parseVnd(250000)).toBe(250000);
    expect(parseVnd("250,000")).toBe(250000);
    expect(parseVnd("250.000")).toBe(250000);
    expect(parseVnd("n/a")).toBe(0);
  });

  it("parses USDT exactly, never through a float", () => {
    expect(parseUsdtToMicro("10")).toBe(10_000_000);
    expect(parseUsdtToMicro("10.5")).toBe(10_500_000);
    expect(parseUsdtToMicro("0.000001")).toBe(1);
    // More precision than micro-USDT cannot be represented: reject, do not round.
    expect(parseUsdtToMicro("0.0000001")).toBeNull();
    expect(parseUsdtToMicro("1e3")).toBeNull();
    expect(parseUsdtToMicro("-1")).toBeNull();
  });

  it("formats money the way the order page must show it", () => {
    expect(formatVnd(250000)).toBe("250.000đ");
    expect(formatUsdt(10_500_000)).toBe("10.5");
    expect(formatUsdt(10_000_000)).toBe("10");
  });

  it("requires exact VND and only refuses underpaid USDT", () => {
    expect(amountSatisfies({ currency: "VND", received: 250000, expected: 250000 })).toBe("ok");
    expect(amountSatisfies({ currency: "VND", received: 249999, expected: 250000 })).toBe("amount_mismatch");
    expect(amountSatisfies({ currency: "USDT", received: 11_000_000, expected: 10_000_000 })).toBe("ok");
    expect(amountSatisfies({ currency: "USDT", received: 9_000_000, expected: 10_000_000 })).toBe("underpaid");
    expect(amountSatisfies({ currency: "VND", received: 1, expected: 0 })).toBe("amount_mismatch");
  });
});

describe("provider normalization", () => {
  it("normalizes a SePay webhook row and dedups by bank reference", () => {
    const webhook = normalizeSepay({
      id: 92704,
      gateway: "Vietcombank",
      transactionDate: "2026-11-29 08:30:15",
      accountNumber: "0071001234567",
      content: "CK DF7K3Q9MZ4",
      transferType: "in",
      transferAmount: 250000,
      referenceCode: "FT26123456789",
    });
    expect(webhook).not.toBeNull();
    expect(webhook?.direction).toBe("in");
    expect(webhook?.amount).toBe(250000);
    expect(webhook?.currency).toBe("VND");
    // 08:30 Vietnam time is 01:30 UTC.
    expect(new Date(webhook!.occurredAt!).toISOString()).toBe("2026-11-29T01:30:15.000Z");

    // The same transfer seen through the v2 API has a UUID id; the reference keeps it
    // one row instead of two.
    const polled = normalizeSepay({
      id: "0f3c1a1e-4a5b-4c6d-8e9f-0123456789ab",
      transaction_date: "2026-11-29 08:30:15",
      account_number: "0071001234567",
      transaction_content: "CK DF7K3Q9MZ4",
      transfer_type: "in",
      amount_in: 250000,
      amount_out: 0,
      reference_number: "FT26123456789",
    });
    expect(polled?.externalId).toBe(webhook?.externalId);
  });

  it("treats outgoing money as out and never as a payment", () => {
    const tx = normalizeSepay({
      id: 5,
      transactionDate: "2026-11-29 08:30:00",
      transferType: "out",
      transferAmount: 100000,
      content: "chuyen di",
    });
    expect(tx?.direction).toBe("out");
  });

  it("derives direction from the split amounts when transferType is missing", () => {
    const tx = normalizeSepay({
      id: 6,
      transaction_date: "2026-11-29 08:30:00",
      amount_in: 50000,
      amount_out: 0,
    });
    expect(tx?.direction).toBe("in");
    expect(tx?.amount).toBe(50000);
  });

  it("drops a SePay row with no id", () => {
    expect(normalizeSepay({ content: "DF7K3Q9MZ4", transferAmount: 1 })).toBeNull();
  });

  it("treats an unknown web2m direction as out", () => {
    const tx = normalizeWeb2m({ transactionID: "FT1", type: "??", amount: 1000, description: "x" });
    expect(tx?.direction).toBe("out");
  });

  it("strips spaces from web2m ids so one transfer is one row", () => {
    const a = normalizeWeb2m({ transactionID: "FT24012 345678", type: "IN", amount: 1000 });
    const b = normalizeWeb2m({ transactionID: "FT24012345678", type: "IN", amount: 1000 });
    expect(a?.externalId).toBe(b?.externalId);
  });

  it("ignores a Binance row with no USDT leg instead of mispricing BNB", () => {
    expect(normalizeBinance({ transactionId: "1", amount: "5", currency: "BNB" })).toBeNull();
  });

  it("reads Binance direction from the sign and ignores extra decimals it cannot hold", () => {
    const tx = normalizeBinance({
      transactionId: "9",
      transactionTime: 1790000000000,
      fundsDetail: [{ currency: "USDT", amount: "10.5" }],
    });
    expect(tx?.direction).toBe("in");
    expect(tx?.amount).toBe(10_500_000);

    const out = normalizeBinance({
      transactionId: "10",
      transactionTime: 1790000000000,
      fundsDetail: [{ currency: "USDT", amount: "-10.5" }],
    });
    expect(out?.direction).toBe("out");
  });
});
