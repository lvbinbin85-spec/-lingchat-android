import { test } from "node:test";
import assert from "node:assert/strict";
import { licensedFeedBookSchema } from "./licensed-feed-schema.js";

const now = Date.now();
const validBook = {
  provider: "partner-demo",
  providerBookId: "book-001",
  title: "授权测试作品",
  author: "测试作者",
  description: "仅用于验证导入格式。",
  coverUrl: null,
  metadataDisplayAllowed: true,
  readerAccess: "IN_APP_GRANTED",
  category: "测试",
  tags: ["测试"],
  rightsBasis: "PARTNER_LICENSE",
  rightsEvidenceReference: "internal-contracts/partner-demo/book-001",
  authorizationReference: "CONTRACT-2026-001",
  rightsTerritory: "SG",
  rightsStartAt: new Date(now - 24 * 60 * 60 * 1000).toISOString(),
  rightsEndAt: new Date(now + 365 * 24 * 60 * 60 * 1000).toISOString(),
  licenseReference: "CONTRACT-2026-001",
  attributionText: "由权利人依授权协议提供。",
  sourceUrl: "https://partner.example/books/book-001",
  isCompleted: true,
  chapters: [
    { chapterNumber: 1, title: "第一章", content: "测试正文。" },
    { chapterNumber: 2, title: "第二章", content: "测试正文。" }
  ]
};

test("licensed feed accepts a complete record with explicit in-app and metadata rights", () => {
  const result = licensedFeedBookSchema.safeParse(validBook);
  assert.equal(result.success, true);
});

test("licensed feed rejects a commercial book without a signed authorization reference", () => {
  const result = licensedFeedBookSchema.safeParse({
    ...validBook,
    authorizationReference: null
  });
  assert.equal(result.success, false);
});

test("licensed feed rejects a cover without separate display rights", () => {
  const result = licensedFeedBookSchema.safeParse({
    ...validBook,
    coverUrl: "https://partner.example/covers/book-001.jpg",
    coverDisplayAllowed: true
  });
  assert.equal(result.success, false);
});

test("licensed feed rejects missing, duplicate and non-contiguous chapter numbers", () => {
  const duplicate = licensedFeedBookSchema.safeParse({
    ...validBook,
    chapters: [
      { chapterNumber: 1, title: "第一章", content: "测试正文。" },
      { chapterNumber: 1, title: "重复第一章", content: "测试正文。" }
    ]
  });
  assert.equal(duplicate.success, false);

  const gap = licensedFeedBookSchema.safeParse({
    ...validBook,
    chapters: [
      { chapterNumber: 1, title: "第一章", content: "测试正文。" },
      { chapterNumber: 3, title: "第三章", content: "测试正文。" }
    ]
  });
  assert.equal(gap.success, false);
});

test("licensed feed rejects future, expired and non-standard territories", () => {
  const future = licensedFeedBookSchema.safeParse({
    ...validBook,
    rightsStartAt: "2999-01-01T00:00:00.000Z"
  });
  assert.equal(future.success, false);

  const expired = licensedFeedBookSchema.safeParse({
    ...validBook,
    rightsEndAt: "2000-01-01T00:00:00.000Z"
  });
  assert.equal(expired.success, false);

  const invalidTerritory = licensedFeedBookSchema.safeParse({
    ...validBook,
    rightsTerritory: "WORLDWIDE"
  });
  assert.equal(invalidTerritory.success, false);
});

test("licensed feed permits a cover only when the explicit cover licence is supplied", () => {
  const result = licensedFeedBookSchema.safeParse({
    ...validBook,
    coverUrl: "https://partner.example/covers/book-001.jpg",
    coverDisplayAllowed: true,
    coverLicenseReference: "CONTRACT-2026-001#cover"
  });
  assert.equal(result.success, true);
});

test("licensed feed rejects an insecure external cover URL", () => {
  const result = licensedFeedBookSchema.safeParse({
    ...validBook,
    coverUrl: "http://partner.example/covers/book-001.jpg",
    coverDisplayAllowed: true,
    coverLicenseReference: "CONTRACT-2026-001#cover"
  });
  assert.equal(result.success, false);
});
