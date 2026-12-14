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

async function main(): Promise<void> {
  // The adapter performs a strict work-page check for the worldwide
  // public-domain statement before any catalog record can be published.
  const [work] = await adapter.searchBooks("", 1, 1);
  if (!work) throw new Error("No rights-verified Wikisource work was returned.");

  const chapters = await adapter.listChapters(work.externalId);
  if (chapters.length !== 120) {
    throw new Error(`Refusing to publish an incomplete work: expected 120 chapters, got ${chapters.length}.`);
  }

  // Mark the source/book hidden while syncing. A crash or failed download
  // therefore cannot expose a partial edition to readers.
  const source = await prisma.novelSource.upsert({
    where: { slug: adapter.key },
    create: {
      slug: adapter.key,
      displayName: adapter.displayName,
      kind: "OPEN_LICENSE",
      adapterKey: adapter.key,
      enabled: false,
      licenseStatus: "PENDING",
      termsUrl: "https://zh.wikisource.org/wiki/Wikisource:%E7%89%88%E6%9D%83%E4%BF%A1%E6%81%AF/%E5%85%A8%E6%96%87",
      attributionText: "作品原文须逐本核实公有领域状态；维基文库数字转录按 CC BY-SA 4.0 署名并以相同方式共享。"
    },
    update: {
      displayName: adapter.displayName,
      adapterKey: adapter.key,
      enabled: false,
      licenseStatus: "PENDING"
    }
  });

  const book = await prisma.novelBook.upsert({
    where: {
      sourceId_externalId: {
        sourceId: source.id,
        externalId: work.externalId
      }
    },
    create: {
      sourceId: source.id,
      externalId: work.externalId,
      title: work.title,
      author: work.author ?? null,
      description: work.description ?? null,
      language: work.language ?? "zh",
      categories: work.categories ?? [],
      tags: work.tags ?? [],
      licenseStatus: "PENDING",
      licenseReference: work.licenseReference,
      attributionText: work.attributionText ?? null,
      isVisible: false,
      totalChapters: 0
    },
    update: {
      title: work.title,
      author: work.author ?? null,
      description: work.description ?? null,
      language: work.language ?? "zh",
      categories: work.categories ?? [],
      tags: work.tags ?? [],
      licenseStatus: "PENDING",
      licenseReference: work.licenseReference,
      attributionText: work.attributionText ?? null,
      isVisible: false
    }
  });

  let imported = 0;
  for (const chapterIndex of chapters) {
    const chapter = await adapter.getChapter(work.externalId, chapterIndex.externalId);
    await prisma.novelChapter.upsert({
      where: {
        bookId_externalId: {
          bookId: book.id,
          externalId: chapter.externalId
        }
      },
      create: {
        bookId: book.id,
        externalId: chapter.externalId,
        chapterNumber: chapter.chapterNumber,
        title: chapter.title,
        content: chapter.content,
        isFree: true,
        sourceUrl: chapter.sourceUrl ?? null,
        licenseReference: chapter.licenseReference ?? work.licenseReference,
        attributionText: chapter.attributionText ?? work.attributionText ?? null
      },
      update: {
        chapterNumber: chapter.chapterNumber,
        title: chapter.title,
        content: chapter.content,
        isFree: true,
        sourceUrl: chapter.sourceUrl ?? null,
        licenseReference: chapter.licenseReference ?? work.licenseReference,
        attributionText: chapter.attributionText ?? work.attributionText ?? null
      }
    });
    imported++;
    process.stdout.write(`\rSynced ${imported}/${chapters.length} chapters`);
  }

  // Publish only after all chapters were fetched and written successfully.
  await prisma.$transaction([
    prisma.novelBook.update({
      where: { id: book.id },
      data: {
        totalChapters: imported,
        isVisible: true,
        licenseStatus: "ACTIVE"
      }
    }),
    prisma.novelSource.update({
      where: { id: source.id },
      data: {
        enabled: true,
        licenseStatus: "ACTIVE",
        attributionText: "《三国演义》原作全球公有领域；维基文库转录文本按 CC BY-SA 4.0 署名并以相同方式共享。"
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
