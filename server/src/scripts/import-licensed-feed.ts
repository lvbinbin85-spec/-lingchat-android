import "dotenv/config";
import { createReadStream } from "node:fs";
import { createHash } from "node:crypto";
import { createInterface } from "node:readline";
import { PrismaClient } from "../generated/prisma/client.js";
import { PrismaPg } from "@prisma/adapter-pg";
import { licensedFeedBookSchema, type LicensedFeedBook } from "../novels/licensed-feed-schema.js";

const databaseUrl = process.env.DATABASE_URL;
if (!databaseUrl) {
  throw new Error("DATABASE_URL must be configured to import a licensed novel feed.");
}

const feedPathInput = process.argv[2] ?? process.env.NOVEL_LICENSED_FEED_FILE;
if (!feedPathInput) {
  throw new Error("Pass a JSONL feed path: npm run catalog:import-licensed-feed -- ./feed.jsonl");
}
const feedPath: string = feedPathInput;
if (process.env.NOVEL_FEED_APPROVED !== "true") {
  throw new Error("Set NOVEL_FEED_APPROVED=true only after manually verifying the signed licence, permitted territories, in-app reader right, metadata display right, cover right and chapter delivery source.");
}

const prisma = new PrismaClient({
  adapter: new PrismaPg({
    connectionString: databaseUrl,
    max: 2,
    connectionTimeoutMillis: 10000,
    idleTimeoutMillis: 30000
  })
});

async function importBook(book: LicensedFeedBook): Promise<"imported" | "skipped"> {
  const unique = {
    provider_providerBookId: {
      provider: book.provider,
      providerBookId: book.providerBookId
    }
  };

  const existing = await prisma.novelBook.findUnique({
    where: unique,
    select: {
      id: true,
      isPublished: true,
      rightsStatus: true,
      licenseReference: true,
      rightsEvidenceReference: true,
      authorizationReference: true,
      coverLicenseReference: true,
      rightsBasis: true,
      metadataDisplayAllowed: true,
      readerAccessMode: true,
      rightsTerritory: true,
      rightsStartAt: true,
      rightsEndAt: true,
      tags: true,
      title: true,
      author: true,
      description: true,
      coverUrl: true,
      category: true,
      isCompleted: true,
      sortWeight: true,
      chapters: {
        orderBy: { chapterNumber: "asc" },
        select: {
          chapterNumber: true, title: true, content: true,
          sourceUrl: true, licenseReference: true, attributionText: true,
          isPublished: true
        }
      }
    }
  });

  if (existing?.isPublished) {
    const expectedChapters = [...book.chapters].sort((a, b) => a.chapterNumber - b.chapterNumber);
    const sameChapters =
      existing.chapters.length === expectedChapters.length &&
      existing.chapters.every((saved, index) => {
        const next = expectedChapters[index];
        if (!next) return false;
        return saved.chapterNumber === next.chapterNumber &&
          saved.title === next.title &&
          createHash("sha256").update(saved.content).digest("hex") ===
            createHash("sha256").update(next.content).digest("hex") &&
          saved.sourceUrl === (next.sourceUrl ?? book.sourceUrl) &&
          saved.licenseReference === (next.licenseReference ?? book.licenseReference) &&
          saved.attributionText === (next.attributionText ?? book.attributionText) &&
          saved.isPublished;
      });
    const sameMetadata =
      existing.rightsStatus === "LICENSED" &&
      existing.licenseReference === book.licenseReference &&
      existing.rightsEvidenceReference === book.rightsEvidenceReference &&
      existing.authorizationReference === (book.authorizationReference ?? null) &&
      existing.coverLicenseReference === (book.coverLicenseReference ?? null) &&
      existing.rightsBasis === book.rightsBasis &&
      existing.metadataDisplayAllowed === true &&
      existing.readerAccessMode === "IN_APP_GRANTED" &&
      existing.rightsTerritory === book.rightsTerritory &&
      existing.rightsStartAt?.getTime() === new Date(book.rightsStartAt).getTime() &&
      (existing.rightsEndAt?.getTime() ?? null) === (book.rightsEndAt ? new Date(book.rightsEndAt).getTime() : null) &&
      JSON.stringify(existing.tags) === JSON.stringify(book.tags) &&
      existing.title === book.title &&
      existing.author === book.author &&
      existing.description === book.description &&
      existing.coverUrl === (book.coverUrl ?? null) &&
      existing.category === book.category &&
      existing.isCompleted === book.isCompleted &&
      existing.sortWeight === book.sortWeight;
    if (sameMetadata && sameChapters) return "skipped";
    throw new Error(
      `Published work ${book.provider}/${book.providerBookId} differs from this feed; refusing in-place overwrite. Use an approved version migration.`
    );
  }

  const metadata = {
    title: book.title,
    author: book.author,
    description: book.description,
    coverUrl: book.coverUrl ?? null,
    category: book.category,
    tags: book.tags,
    sourceType: "LICENSED",
    provider: book.provider,
    providerBookId: book.providerBookId,
    rightsStatus: "LICENSED",
    rightsTerritory: book.rightsTerritory,
    rightsStartAt: new Date(book.rightsStartAt),
    rightsEndAt: book.rightsEndAt ? new Date(book.rightsEndAt) : null,
    licenseReference: book.licenseReference,
    attributionText: book.attributionText,
    rightsEvidenceReference: book.rightsEvidenceReference,
    authorizationReference: book.authorizationReference ?? null,
    coverLicenseReference: book.coverLicenseReference ?? null,
    rightsBasis: book.rightsBasis,
    metadataDisplayAllowed: book.metadataDisplayAllowed,
    readerAccessMode: book.readerAccess,
    isPublished: false,
    isCompleted: book.isCompleted,
    sortWeight: book.sortWeight
  };

  const savedBook = await prisma.novelBook.upsert({
    where: unique,
    create: metadata,
    update: metadata
  });

  // Every imported chapter remains hidden until the complete index is saved.
  await prisma.novelChapter.updateMany({
    where: { bookId: savedBook.id },
    data: { isPublished: false, publishedAt: null }
  });

  const expectedChapterNumbers = book.chapters.map((chapter) => chapter.chapterNumber);
  // A previous interrupted draft import may have left extra, unpublished
  // chapter rows. Remove only rows outside this validated feed's complete index.
  await prisma.novelChapter.deleteMany({
    where: {
      bookId: savedBook.id,
      chapterNumber: { notIn: expectedChapterNumbers }
    }
  });

  for (const chapter of [...book.chapters].sort((a, b) => a.chapterNumber - b.chapterNumber)) {
    await prisma.novelChapter.upsert({
      where: {
        bookId_chapterNumber: {
          bookId: savedBook.id,
          chapterNumber: chapter.chapterNumber
        }
      },
      create: {
        bookId: savedBook.id,
        chapterNumber: chapter.chapterNumber,
        title: chapter.title,
        content: chapter.content,
        wordCount: [...chapter.content].length,
        isPublished: false,
        publishedAt: null,
        sourceUrl: chapter.sourceUrl ?? book.sourceUrl,
        licenseReference: chapter.licenseReference ?? book.licenseReference,
        attributionText: chapter.attributionText ?? book.attributionText
      },
      update: {
        title: chapter.title,
        content: chapter.content,
        wordCount: [...chapter.content].length,
        isPublished: false,
        publishedAt: null,
        sourceUrl: chapter.sourceUrl ?? book.sourceUrl,
        licenseReference: chapter.licenseReference ?? book.licenseReference,
        attributionText: chapter.attributionText ?? book.attributionText
      }
    });
  }

  const savedChapters = await prisma.novelChapter.findMany({
    where: { bookId: savedBook.id },
    orderBy: { chapterNumber: "asc" },
    select: { chapterNumber: true, isPublished: true }
  });
  const expected = [...book.chapters].map((chapter) => chapter.chapterNumber).sort((a, b) => a - b);
  const actual = savedChapters.map((chapter) => chapter.chapterNumber);
  if (
    actual.length !== expected.length ||
    actual.some((chapterNumber, index) => chapterNumber !== expected[index]) ||
    savedChapters.some((chapter) => chapter.isPublished)
  ) {
    throw new Error(
      `Refusing to publish incomplete feed entry ${book.provider}/${book.providerBookId}.`
    );
  }

  await prisma.$transaction([
    prisma.novelChapter.updateMany({
      where: { bookId: savedBook.id },
      data: { isPublished: true, publishedAt: new Date() }
    }),
    prisma.novelBook.update({
      where: { id: savedBook.id },
      data: { isPublished: true, rightsStatus: "LICENSED" }
    })
  ]);

  return "imported";
}

async function main(): Promise<void> {
  const lines = createInterface({
    input: createReadStream(feedPath, { encoding: "utf8" }),
    crlfDelay: Infinity
  });
  const seen = new Set<string>();
  let lineNumber = 0;
  let imported = 0;
  let skipped = 0;

  for await (const line of lines) {
    lineNumber += 1;
    if (!line.trim()) continue;

    let raw: unknown;
    try {
      raw = JSON.parse(line);
    } catch {
      throw new Error(`Invalid JSON on feed line ${lineNumber}; no further books were processed.`);
    }

    const parsed = licensedFeedBookSchema.safeParse(raw);
    if (!parsed.success) {
      throw new Error(
        `Invalid rights/feed data on line ${lineNumber}: ${JSON.stringify(parsed.error.flatten())}`
      );
    }

    const book = parsed.data;
    const key = `${book.provider}:${book.providerBookId}`;
    if (seen.has(key)) throw new Error(`Duplicate feed item on line ${lineNumber}: ${key}`);
    seen.add(key);

    const result = await importBook(book);
    if (result === "imported") imported += 1;
    else skipped += 1;
    process.stdout.write(
      `\rProcessed ${imported + skipped} books (imported ${imported}, already complete ${skipped})`
    );
  }

  process.stdout.write(
    `\nFeed complete: ${imported} imported, ${skipped} already published and skipped.\n`
  );
}

main()
  .catch((error: unknown) => {
    console.error("\nLicensed feed import stopped safely.", error);
    process.exitCode = 1;
  })
  .finally(async () => {
    await prisma.$disconnect();
  });
