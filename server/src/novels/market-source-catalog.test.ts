import { test } from "node:test";
import assert from "node:assert/strict";
import {
  NOVEL_MARKET_SOURCES,
  validateNovelMarketSources
} from "./market-source-catalog.js";

test("market source registry has unique, valid, official HTTPS source records", () => {
  assert.doesNotThrow(() => validateNovelMarketSources());
  assert.ok(NOVEL_MARKET_SOURCES.length >= 20);
});

test("metadata discovery providers are not represented as full-text sources", () => {
  for (const source of NOVEL_MARKET_SOURCES.filter((item) => item.kind === "METADATA_DISCOVERY")) {
    assert.equal(source.integrationMode, "METADATA_ONLY_NO_GENERAL_FULL_TEXT");
  }
});

test("commercial providers all require an explicit licensed partner feed", () => {
  for (const source of NOVEL_MARKET_SOURCES.filter((item) => item.kind === "COMMERCIAL_READING_PLATFORM")) {
    assert.equal(source.integrationMode, "LICENSED_PARTNER_FEED_REQUIRED");
  }
});
