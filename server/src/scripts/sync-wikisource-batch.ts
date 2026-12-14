import "dotenv/config";
import { PrismaClient } from "../generated/prisma/client.js";
import { PrismaPg } from "@prisma/adapter-pg";
import { WikisourceBatchAdapter } from "../novels/wikisource-batch-adapter.js";

const databaseUrl = process.env.DATABASE_URL;
if (!databaseUrl) {
  throw new Error("DATABASE_URL must be configured to sync the open novel catalog.");
}

const maxBooks = readPositiveInteger(
  process.env.WIKISOURCE_BATCH_MAX_BOOKS ?? process.argv[2],
  1,
  20
);
const maxPages = readPositiveInteger(process.env.WIKISOURCE_BATCH_MAX_PAGES, 10, 100);
const pageSize = readPositiveInteger(process.env.WIKISOURCE_BATCH_PAGE_SIZE, 20, 50);

function readPositiveInteger(value: string | undefined, fallback: number, maximum: number): number {
  if (!value) return fallback;
  const parsed = Number.parseInt(value, 10);
  if (!Number.isInteger(parsed) || parsed < 1) {
    throw new Error("Wikisource batch limits must be positive integers.");
  }
  return Math.min(parsed, maximum);
}

const prisma = new PrismaClient({
  adapter: new PrismaPg({
    connectionString: databaseUrl,
    max: 2,
    connectionTimeoutMillis: 10000,
    idleTimeoutMillis: 30000
  })
});

const adapter = new WikisourceBatchAdapter();
const LICENSE = "https://creativecommons.org/licenses/by-sa/4.0/";
const RIGHTS_START = new Date("1900-01-01T00:00:00.000Z");

async function alreadyPublished(title: string, externalBookId: string): Promise<boolean> {
  const existing = await prisma.novelBook.findFirst({
    where: {
      isPublished: true,
      OR: [
        { title },
        { provider: "wikisource-zh", providerBookId: externalBookId }
      ]
    },
    select: { id: true }
  });
  return Boolean(existing);
}

async function importWork(work: Awaited<ReturnType<typeof adapter.searchBooks>>[number]): Promise<"imported" | "skipped"> {
  const chapters = await adapter.listChapters(work.externalId);
  if (chapters.length < 5) throw new Error(`Refusing to import ${work.title}: chapter index is too short.`);
  if (await alreadyPublished(work.title, work.externalId)) return "skipped";

  const unique = {
    provider_providerBookId: {
      provider: adapter.key,
      providerBookId: work.externalId
    }
  };
  const metadata = {
    title: work.title,
    author: work.author ?? "佚名",
    description: work.description ?? "维基文库全球公版作品。",
    coverUrl: null,
    category: "中国古典小说",
    tags: [...new Set([...(work.tags ?? []), "小说", "CC BY-SA 4.0"])],
    sourceType: "LICENSED",
    provider: adapter.key,
    providerBookId: work.externalId,
    rightsStatus: "LICENSED",
    rightsTerritory: "WORLD",
    rightsStartAt: RIGHTS_START,
    rightsEndAt: null,
    licenseReference: LICENSE,
    attributionText: work.attributionText ?? "",
    rightsEvidenceReference: work.sourceUrl ?? "",
    authorizationReference: null,
    coverLicenseReference: null,
    rightsBasis: "OPEN_LICENSE",
    metadataDisplayAllowed: true,
    readerAccessMode: "IN_APP_GRANTED",
    isPublished: false,
    isCompleted: true,
    sortWeight: 20
  };

  const savedBook = await prisma.novelBook.upsert({
    where: unique,
    create: metadata,
    update: metadata
  });

  await prisma.novelChapter.updateMany({
    where: { bookId: savedBook.id },
    data: { isPublished: false, publishedAt: null }
  });
  await prisma.novelChapter.deleteMany({
    where: {
      bookId: savedBook.id,
      chapterNumber: { notIn: chapters.map((chapter) => chapter.chapterNumber) }
    }
  });

  let saved = 0;
  for (const chapterRef of chapters) {
    const chapter = await adapter.getChapter(work.externalId, chapterRef.externalId);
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
        sourceUrl: chapter.sourceUrl ?? null,
        licenseReference: chapter.licenseReference ?? LICENSE,
        attributionText: chapter.attributionText ?? work.attributionText ?? ""
      },
      update: {
        title: chapter.title,
        content: chapter.content,
        wordCount: [...chapter.content].length,
        isPublished: false,
        publishedAt: null,
        sourceUrl: chapter.sourceUrl ?? null,
        licenseReference: chapter.licenseReference ?? LICENSE,
        attributionText: chapter.attributionText ?? work.attributionText ?? ""
      }
    });
    saved += 1;
    process.stdout.write(`\r《${work.title}》保存章节 ${saved}/${chapters.length}`);
  }

  const savedChapters = await prisma.novelChapter.findMany({
    where: { bookId: savedBook.id },
    orderBy: { chapterNumber: "asc" },
    select: { chapterNumber: true, isPublished: true }
  });
  const expected = chapters.map((chapter) => chapter.chapterNumber);
  const actual = savedChapters.map((chapter) => chapter.chapterNumber);
  if (
    actual.length !== expected.length ||
    actual.some((chapterNumber, index) => chapterNumber !== expected[index]) ||
    savedChapters.some((chapter) => chapter.isPublished)
  ) {
    throw new Error(`Refusing to publish incomplete book ${work.title}.`);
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
  process.stdout.write(`\n已上架《${work.title}》，共 ${saved} 章。\n`);
  return "imported";
}

async function main(): Promise<void> {
  let imported = 0;
  let skipped = 0;
  let rejected = 0;
  let scannedPages = 0;

  for (let page = 1; page <= maxPages && imported < maxBooks; page += 1) {
    const works = await adapter.searchBooks("", page, pageSize);
    scannedPages = page;
    process.stdout.write(`\n维基文库目录页 ${page}：发现 ${works.length} 部权利核验通过的候选作品。\n`);

    for (const work of works) {
      if (imported >= maxBooks) break;
      try {
        const result = await importWork(work);
        if (result === "imported") imported += 1;
        else skipped += 1;
      } catch (error) {
        const message = error instanceof Error ? error.message : String(error);
        const bookDataIsIncomplete =
          message.includes("incomplete chapter sequence") ||
          message.includes("fewer than five numbered chapter pages") ||
          message.includes("has no usable text") ||
          message.includes("chapter not found") ||
          message.includes("Refusing to publish incomplete book");
        if (!bookDataIsIncomplete) throw error;
        rejected += 1;
        console.warn(`\n跳过《${work.title}》：${message}`);
      }
    }

    if (!adapter.hasMoreCandidatePages) break;
  }

  process.stdout.write(
    `\n维基文库批量同步结束：新增上架 ${imported} 部，已存在跳过 ${skipped} 部，核验/导入失败 ${rejected} 部，扫描目录页 ${scannedPages} 页。\n`
  );
}

main()
  .catch((error: unknown) => {
    console.error("\nWikisource batch sync stopped safely; incomplete books remain hidden.", error);
    process.exitCode = 1;
  })
  .finally(async () => {
    await prisma.$disconnect();
  });
