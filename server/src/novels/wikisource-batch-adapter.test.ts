import { test } from "node:test";
import assert from "node:assert/strict";
import { extractWikisourceAuthor, WikisourceBatchAdapter } from "./wikisource-batch-adapter.js";

function jsonResponse(value: unknown): Response {
  return new Response(JSON.stringify(value), {
    status: 200,
    headers: { "Content-Type": "application/json" }
  });
}

const WORK_TITLE = "测试演义";
const RIGHTS_NOTICE =
  "此明朝作品在全世界都属于公有领域，因为作者逝世已经超过100年，且作品于1931年1月1日之前出版。";

function rightsResponse(options?: { template?: boolean; templateTitle?: string; notice?: string }) {
  return jsonResponse({
    parse: {
      title: WORK_TITLE,
      revid: 456,
      templates: options?.template === false
        ? [{ ns: 10, title: "模板:普通作品" }]
        : [{ ns: 10, title: options?.templateTitle ?? "模板:明朝作品" }],
      text: `<div><p>作者：测试作者。</p><span class="noprint">${options?.notice ?? RIGHTS_NOTICE}</span></div>`
    }
  });
}

function linksResponse(count = 5) {
  const numerals = ["一", "二", "三", "四", "五", "六"];
  return jsonResponse({
    query: {
      pages: [{
        title: WORK_TITLE,
        links: Array.from({ length: count }, (_unused, index) => ({
          ns: 0,
          title: `${WORK_TITLE}/第${numerals[index] ?? String(index + 1)}回`
        }))
      }]
    }
  });
}

test("batch adapter discovers paginated pages only after verifying the worldwide-PD notice", async () => {
  let embeddedCalls = 0;
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("list") === "embeddedin") {
      embeddedCalls += 1;
      if (embeddedCalls === 1) {
        return jsonResponse({
          query: { embeddedin: [{ title: WORK_TITLE }] },
          continue: { continue: "-||", eicontinue: "下一页" }
        });
      }
      return jsonResponse({ query: { embeddedin: [] } });
    }
    if (url.searchParams.get("action") === "parse") {
      assert.equal(url.searchParams.get("page"), WORK_TITLE);
      return rightsResponse();
    }
    throw new Error(`Unexpected request: ${url}`);
  };

  const adapter = new WikisourceBatchAdapter(fetchMock, 0);
  const firstPage = await adapter.searchBooks("", 1, 20);
  const secondPage = await adapter.searchBooks("", 2, 20);
  assert.equal(firstPage.length, 1);
  assert.equal(firstPage[0]?.title, WORK_TITLE);
  assert.equal(firstPage[0]?.author, "测试作者");
  assert.equal(firstPage[0]?.licenseReference, "https://creativecommons.org/licenses/by-sa/4.0/");
  assert.equal(secondPage.length, 0);
  assert.equal(embeddedCalls, 2);
});

test("batch adapter rejects pages without the explicit worldwide-PD template", async () => {
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("list") === "embeddedin") {
      return jsonResponse({ query: { embeddedin: [{ title: WORK_TITLE }] } });
    }
    if (url.searchParams.get("action") === "parse") {
      return rightsResponse({ template: false });
    }
    throw new Error("Unexpected request");
  };

  const adapter = new WikisourceBatchAdapter(fetchMock, 0);
  assert.deepEqual(await adapter.searchBooks("", 1, 20), []);
});

test("batch adapter rejects pages when any required rights statement is absent", async () => {
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("list") === "embeddedin") {
      return jsonResponse({ query: { embeddedin: [{ title: WORK_TITLE }] } });
    }
    if (url.searchParams.get("action") === "parse") {
      return rightsResponse({ notice: "此作品属于公有领域。" });
    }
    throw new Error("Unexpected request");
  };

  const adapter = new WikisourceBatchAdapter(fetchMock, 0);
  assert.deepEqual(await adapter.searchBooks("", 1, 20), []);
});

test("chapter discovery requires a complete numbered sequence and reads chapter text", async () => {
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    const action = url.searchParams.get("action");
    if (action === "parse" && url.searchParams.get("page") === WORK_TITLE) {
      return rightsResponse();
    }
    if (action === "query" && url.searchParams.get("prop") === "links") {
      return linksResponse();
    }
    if (action === "parse" && url.searchParams.get("page") === `${WORK_TITLE}/第一回`) {
      return jsonResponse({
        parse: {
          title: `${WORK_TITLE}/第一回`,
          revid: 789,
          text: `<div><p>第一回</p><p>${"正文内容。".repeat(30)}</p></div>`
        }
      });
    }
    throw new Error(`Unexpected request: ${url}`);
  };

  const adapter = new WikisourceBatchAdapter(fetchMock, 0);
  const chapters = await adapter.listChapters(WORK_TITLE);
  assert.equal(chapters.length, 5);
  assert.equal(chapters[0]?.chapterNumber, 1);
  assert.equal(chapters[4]?.chapterNumber, 5);
  const chapter = await adapter.getChapter(WORK_TITLE, `${WORK_TITLE}/第一回`);
  assert.equal(chapter.chapterNumber, 1);
  assert.match(chapter.content, /正文内容/);
  assert.match(chapter.sourceUrl ?? "", /oldid=789/);
});

test("batch adapter refuses incomplete chapter indexes", async () => {
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("action") === "parse") return rightsResponse();
    if (url.searchParams.get("action") === "query") {
      return jsonResponse({
        query: {
          pages: [{
            title: WORK_TITLE,
            links: [1, 2, 4, 5, 6].map((number) => ({
              ns: 0,
              title: `${WORK_TITLE}/第${number}回`
            }))
          }]
        }
      });
    }
    throw new Error("Unexpected request");
  };

  const adapter = new WikisourceBatchAdapter(fetchMock, 0);
  await assert.rejects(
    () => adapter.listChapters(WORK_TITLE),
    /incomplete chapter sequence/
  );
});


test("Wikisource author extraction excludes adjacent navigation and version metadata", () => {
  assert.equal(
    extractWikisourceAuthor("作者：凌濛初 二刻拍案惊奇 → 版本信息 姊妹计划：百科 · 语录 · 数据项"),
    "凌濛初"
  );
  assert.equal(extractWikisourceAuthor("作者：罗贯中。作品目录"), "罗贯中");
  assert.equal(extractWikisourceAuthor("没有作者字段的作品"), "佚名");
});


test("batch adapter resumes from a persisted MediaWiki continuation token", async () => {
  let sawContinuation = false;
  const continuation = { continue: "-||", eicontinue: "下一页" };
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("list") !== "embeddedin") {
      throw new Error(`Unexpected request: ${url}`);
    }
    sawContinuation = true;
    assert.equal(url.searchParams.get("eicontinue"), "下一页");
    assert.equal(url.searchParams.get("continue"), "-||");
    return jsonResponse({ query: { embeddedin: [] } });
  };

  const adapter = new WikisourceBatchAdapter(fetchMock, 0, continuation);
  assert.deepEqual(await adapter.searchBooks("", 1, 20), []);
  assert.equal(sawContinuation, true);
  assert.deepEqual(adapter.continuationState, { __wikisourceTemplateIndex: "1" });
  assert.equal(adapter.hasMoreCandidatePages, true);
});

test("batch adapter advances to another verified historical rights template", async () => {
  const requestedTemplates: string[] = [];
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("list") === "embeddedin") {
      const template = url.searchParams.get("eititle") ?? "";
      requestedTemplates.push(template);
      if (template === "模板:明朝作品") {
        return jsonResponse({ query: { embeddedin: [] } });
      }
      if (template === "模板:明朝作者") {
        return jsonResponse({ query: { embeddedin: [{ title: WORK_TITLE }] } });
      }
      throw new Error(`Unexpected template request: ${template}`);
    }
    if (url.searchParams.get("action") === "parse") {
      return rightsResponse({
        templateTitle: "模板:清朝作者",
        notice: "此清朝作品在全世界都属于公有领域，因为作者逝世已经超过100年，且作品于1931年1月1日之前出版。"
      });
    }
    throw new Error(`Unexpected request: ${url}`);
  };

  const adapter = new WikisourceBatchAdapter(fetchMock, 0);
  const firstPage = await adapter.searchBooks("", 1, 20);
  const secondPage = await adapter.searchBooks("", 2, 20);
  assert.equal(firstPage.length, 0);
  assert.equal(secondPage.length, 1);
  assert.deepEqual(requestedTemplates, ["模板:明朝作品", "模板:明朝作者"]);
  assert.equal(adapter.continuationState?.__wikisourceTemplateIndex, "2");
});

test("batch adapter resumes at a saved historical rights template index", async () => {
  const requestedTemplates: string[] = [];
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("list") !== "embeddedin") {
      throw new Error(`Unexpected request: ${url}`);
    }
    requestedTemplates.push(url.searchParams.get("eititle") ?? "");
    assert.equal(url.searchParams.has("__wikisourceTemplateIndex"), false);
    return jsonResponse({ query: { embeddedin: [] } });
  };

  const adapter = new WikisourceBatchAdapter(
    fetchMock,
    0,
    { __wikisourceTemplateIndex: "2" }
  );
  await adapter.searchBooks("", 1, 20);
  assert.equal(requestedTemplates[0], "模板:清朝作者");
});