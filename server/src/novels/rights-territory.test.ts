import { test } from "node:test";
import assert from "node:assert/strict";
import { resolveNovelTerritory } from "./rights-territory.js";

test("resolves common profile country names and ISO alpha-2 codes", () => {
  assert.equal(resolveNovelTerritory("新加坡"), "SG");
  assert.equal(resolveNovelTerritory("Singapore"), "SG");
  assert.equal(resolveNovelTerritory("中国大陆"), "CN");
  assert.equal(resolveNovelTerritory("US"), "US");
  assert.equal(resolveNovelTerritory("香港, 中国"), "HK");
});

test("unknown or blank profile regions fail closed", () => {
  assert.equal(resolveNovelTerritory(""), null);
  assert.equal(resolveNovelTerritory(null), null);
  assert.equal(resolveNovelTerritory("Earth / Global"), null);
});
