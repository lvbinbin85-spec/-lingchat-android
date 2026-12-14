import "dotenv/config";
import { PrismaClient } from "../generated/prisma/client.js";
import { PrismaPg } from "@prisma/adapter-pg";
import { WikisourceOpenClassicsAdapter } from "../novels/wikisource-adapter.js";

const databaseUrl = process.env.DATABASE_URL;
if (!databaseUrl) {
  throw new Error("DATABASE_URL must be configured to sync the open novel catalog.");
}

const adapter = new WikisourceOpenClassicsAdapter();
const prisma = new PrismaClient({
  adapter: new PrismaPg({
    connectionString: databaseUrl,
    max: 2,
    connectionTimeoutMillis: 10000,
    idleTimeoutMillis: 30000
  })
});

const provider = adapter.key;
const externalBookId = "三國演義";
const licenseReference = "https://creativecommons.org/licenses/by-sa/4.0/";

async function main(): Promise<void> {
  // The source adapter performs an explicit worldwide public-domain check
  // before returning the work, then validates the complete 120-chapter index.
  const [work] = await adapter.searchBooks("", 1, 1);
  if (!work) throw new Error("No rights-verified Wikisource work was returned.");
  const chapterIndex = await adapter.listChapters(work.externalId);
  if (chapterIndex.length !== 120) {
    throw new Error(`Refusing to publish an incomplete work: expected 120 chapters, received ${chapterIndex.length}.`);
  }

  const unique = {
    provider_providerBookId: {
      provider,
      providerBookId: work.externalId
    }
  };

  const existing = await prisma.novelBook.findUnique({
    where: unique,
    select: {
      id: true,
      isPublished: true,
      rightsStatus: true,
      licenseReference: true,
      _count: { select: { chapters: { where: { isPublished: true } } } }
    }
  });
  if (
    existing?.isPublished &&
    existing.rightsStatus === "LICENSED" &&
    existing.licenseReference === licenseReference &&
    existing._count.chapters === 120
  ) {
    process.stdout.write("Verified Wikisource edition is already complete; import skipped.\n");
    return;
  }

  const attributionText =
    `原作《${work.title}》：维基文库作品页标示为全球公有领域。数字转录文本：维基文库“${work.externalId}”，CC BY-SA 4.0；保留来源链接和修订版本。夏小集仅调整为适配阅读器的章节排版。许可说明：${licenseReference}`;

  // Keep the whole work hidden while importing. If any remote fetch or write
  // fails, the reader cannot see a partial edition.
  const book = await prisma.novelBook.upsert({
    where: unique,
    create: {
      title: work.title,
      author: work.author ?? "罗贯中",
      description: work.description ?? "明代章回体长篇历史小说。",
      category: "中国古典小说",
      tags: ["三国", "历史", "章回小说", "公版作品"],
      sourceType: "LICENSED",
      provider,
      providerBookId: work.externalId,
      rightsStatus: "LICENSED",
      rightsTerritory: "WORLD",
      rightsStartAt: new Date("1900-01-01T00:00:00.000Z"),
      rightsEndAt: null,
      licenseReference,
      attributionText,
      rightsEvidenceReference: work.sourceUrl ?? licenseReference,
      authorizationReference: null,
      coverLicenseReference: null,
      rightsBasis: "OPEN_LICENSE",
      metadataDisplayAllowed: true,
      readerAccessMode: "IN_APP_GRANTED",
      isPublished: false,
      isCompleted: true,
      sortWeight: 100
    },
    update: {
      title: work.title,
      author: work.author ?? "罗贯中",
      description: work.description ?? "明代章回体长篇历史小说。",
      category: "中国古典小说",
      tags: ["三国", "历史", "章回小说", "公版作品"],
      sourceType: "LICENSED",
      rightsStatus: "LICENSED",
      rightsTerritory: "WORLD",
      rightsStartAt: new Date("1900-01-01T00:00:00.000Z"),
      rightsEndAt: null,
      licenseReference,
      attributionText,
      rightsEvidenceReference: work.sourceUrl ?? licenseReference,
      authorizationReference: null,
      coverLicenseReference: null,
      rightsBasis: "OPEN_LICENSE",
      metadataDisplayAllowed: true,
      readerAccessMode: "IN_APP_GRANTED",
      isPublished: false,
      isCompleted: true,
      sortWeight: 100
    }
  });

  await prisma.novelChapter.updateMany({
    where: { bookId: book.id },
    data: { isPublished: false, publishedAt: null }
  });

  let imported = 0;
  for (const chapterRef of chapterIndex) {
    const chapter = await adapter.getChapter(work.externalId, chapterRef.externalId);
    await prisma.novelChapter.upsert({
      where: {
        bookId_chapterNumber: {
          bookId: book.id,
          chapterNumber: chapter.chapterNumber
        }
      },
      create: {
        bookId: book.id,
        chapterNumber: chapter.chapterNumber,
        title: chapter.title,
        content: chapter.content,
        wordCount: [...chapter.content].length,
        isPublished: false,
        publishedAt: null,
        sourceUrl: chapter.sourceUrl ?? null,
        licenseReference: chapter.licenseReference ?? licenseReference,
        attributionText: chapter.attributionText ?? attributionText
      },
      update: {
        title: chapter.title,
        content: chapter.content,
        wordCount: [...chapter.content].length,
        isPublished: false,
        publishedAt: null,
        sourceUrl: chapter.sourceUrl ?? null,
        licenseReference: chapter.licenseReference ?? licenseReference,
        attributionText: chapter.attributionText ?? attributionText
      }
    });
    imported += 1;
    process.stdout.write(`\\rFetched and saved ${imported}/${chapterIndex.length} chapters`);
  }

  if (imported !== 120) {
    throw new Error(`Refusing to publish an incomplete work: saved ${imported}/120 chapters.`);
  }

  // Publish all chapters and the book together, only after every chapter was saved.
  await prisma.$transaction([
    prisma.novelChapter.updateMany({
      where: { bookId: book.id },
      data: { isPublished: true, publishedAt: new Date() }
    }),
    prisma.novelBook.update({
      where: { id: book.id },
      data: {
        isPublished: true,
        rightsStatus: "LICENSED",
        licenseReference,
        attributionText,
        isCompleted: true
      }
    })
  ]);

  process.stdout.write(`\nPublished 《${work.title}》 with ${imported} verified chapters.\n`);
}

main()
  .catch((error: unknown) => {
    console.error("\nWikisource sync failed; the work remains hidden until a complete sync succeeds.", error);
    process.exitCode = 1;
  })
  .finally(async () => {
    await prisma.$disconnect();
  });
