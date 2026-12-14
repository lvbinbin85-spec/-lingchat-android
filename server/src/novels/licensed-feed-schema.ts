import { z } from "zod";

const licensedFeedChapterSchema = z.object({
  chapterNumber: z.number().int().positive(),
  title: z.string().trim().min(1).max(200),
  content: z.string().min(1).max(200000),
  sourceUrl: z.string().url().refine((value) => value.startsWith("https://"), "Chapter source URL must use HTTPS.").optional().nullable(),
  licenseReference: z.string().trim().min(1).max(2048).optional().nullable(),
  attributionText: z.string().trim().min(1).max(12000).optional().nullable()
});

export const licensedFeedBookSchema = z.object({
  provider: z.string().trim().min(2).max(80),
  providerBookId: z.string().trim().min(1).max(180),
  title: z.string().trim().min(1).max(160),
  author: z.string().trim().min(1).max(80),
  description: z.string().max(8000).default(""),
  coverUrl: z.string().url().max(2048).refine((value) => value.startsWith("https://"), "Cover URL must use HTTPS.").optional().nullable(),
  coverLicenseReference: z.string().trim().min(1).max(2048).optional().nullable(),
  coverDisplayAllowed: z.literal(true).optional(),
  metadataDisplayAllowed: z.literal(true),
  readerAccess: z.literal("IN_APP_GRANTED"),
  category: z.string().trim().min(1).max(40).default("其他"),
  tags: z.array(z.string().trim().min(1).max(24)).max(12).default([]),
  rightsBasis: z.enum(["PARTNER_LICENSE", "PUBLIC_DOMAIN", "OPEN_LICENSE"]),
  rightsEvidenceReference: z.string().trim().min(3).max(2048),
  authorizationReference: z.string().trim().min(3).max(300).optional().nullable(),
  rightsTerritory: z.string().trim().regex(/^(WORLD|[A-Z]{2})$/, "Territory must be WORLD or an ISO alpha-2 code."),
  rightsStartAt: z.string().datetime(),
  rightsEndAt: z.string().datetime().optional().nullable(),
  licenseReference: z.string().trim().min(1).max(2048),
  attributionText: z.string().trim().min(1).max(12000),
  sourceUrl: z.string().url().max(2048).refine((value) => value.startsWith("https://"), "Source URL must use HTTPS."),
  isCompleted: z.boolean().default(false),
  sortWeight: z.number().int().min(-100000).max(100000).default(0),
  chapters: z.array(licensedFeedChapterSchema).min(1).max(10000)
}).superRefine((book, context) => {
  if (book.rightsEndAt && new Date(book.rightsEndAt) <= new Date(book.rightsStartAt)) {
    context.addIssue({
      code: "custom",
      path: ["rightsEndAt"],
      message: "授权结束时间必须晚于开始时间。"
    });
  }
  const now = Date.now();
  if (new Date(book.rightsStartAt).getTime() > now) {
    context.addIssue({
      code: "custom",
      path: ["rightsStartAt"],
      message: "尚未开始的授权不能提前上架。"
    });
  }
  if (book.rightsEndAt && new Date(book.rightsEndAt).getTime() <= now) {
    context.addIssue({
      code: "custom",
      path: ["rightsEndAt"],
      message: "已过期的授权不能导入上架。"
    });
  }
  const totalChapterCharacters = book.chapters.reduce((total, chapter) => total + [...chapter.content].length, 0);
  if (totalChapterCharacters > 25_000_000) {
    context.addIssue({
      code: "custom",
      path: ["chapters"],
      message: "单本作品正文总量不能超过25,000,000字符；请拆成授权范围明确的完整作品记录。"
    });
  }

  if (book.rightsBasis === "PARTNER_LICENSE" && !book.authorizationReference) {
    context.addIssue({
      code: "custom",
      path: ["authorizationReference"],
      message: "商业合作作品必须填写已签署授权合同或授权单编号。"
    });
  }

  if (book.coverUrl && (!book.coverDisplayAllowed || !book.coverLicenseReference)) {
    context.addIssue({
      code: "custom",
      path: ["coverLicenseReference"],
      message: "导入封面前必须明确允许在夏小集展示，并提供封面授权依据。"
    });
  }

  const seen = new Set<number>();
  for (const [index, chapter] of book.chapters.entries()) {
    if (seen.has(chapter.chapterNumber)) {
      context.addIssue({
        code: "custom",
        path: ["chapters", index, "chapterNumber"],
        message: "章节编号不能重复。"
      });
    }
    seen.add(chapter.chapterNumber);
  }

  if (book.chapters.length > 0) {
    const sorted = [...seen].sort((a, b) => a - b);
    const missing: number[] = [];
    for (let expected = 1; expected <= sorted.length; expected += 1) {
      if (sorted[expected - 1] !== expected) missing.push(expected);
    }
    if (missing.length > 0) {
      context.addIssue({
        code: "custom",
        path: ["chapters"],
        message: "章节编号必须从第1章连续排列，不能缺章或从中间章节开始。"
      });
    }
  }
});

export type LicensedFeedBook = z.infer<typeof licensedFeedBookSchema>;
