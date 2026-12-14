import { test } from "node:test";
import assert from "node:assert/strict";
import {
  WikisourceOpenClassicsAdapter,
  mediaWikiHtmlToText
} from "./wikisource-adapter.js";

function jsonResponse(value: unknown): Response {
  return new Response(JSON.stringify(value), {
    status: 200,
    headers: { "Content-Type": "application/json" }
  });
}

const WORK_TITLE = "三國演義";
const RIGHTS_TEMPLATE = "模板:明朝作品";
const RIGHTS_NOTICE =
  "此明朝作品在全世界都属于公有领域，因为作者逝世已经超过100年，且作品于1931年1月1日之前出版。";

function workTemplateResponse(templates: Array<{ ns: number; title: string }> = [
  { ns: 10, title: RIGHTS_TEMPLATE }
]) {
  return jsonResponse({
    parse: {
      title: WORK_TITLE,
      pageid: 123,
      revid: 456,
      templates
    }
  });
}

function templateBodyResponse(text = RIGHTS_NOTICE) {
  return jsonResponse({
    parse: {
      title: RIGHTS_TEMPLATE,
      pageid: 234,
      revid: 567,
      text: `<div><p>${text}</p></div>`
    }
  });
}

function chapterBodyResponse() {
  return jsonResponse({
    parse: {
      title: `${WORK_TITLE}/第001回`,
      pageid: 124,
      revid: 789,
      text: "<div><p>第一回　宴桃园豪杰三结义</p><p>" +
        "话说天下大势，分久必合，合久必分。".repeat(12) +
        "</p></div>"
    }
  });
}

function linksResponse(count = 120) {
  return jsonResponse({
    query: {
      pages: [{
        pageid: 123,
        title: WORK_TITLE,
        links: Array.from({ length: count }, (_unused, index) => ({
          ns: 0,
          title: `${WORK_TITLE}/第${String(index + 1).padStart(3, "0")}回`
        }))
      }]
    }
  });
}

test("MediaWiki HTML becomes readable text while preserving paragraph breaks", () => {
  const result = mediaWikiHtmlToText(
    "<div><p>第一段&nbsp;正文</p><p>第二段&amp;补充</p><sup class=\"reference\">[1]</sup></div>"
  );
  assert.equal(result, "第一段 正文\n第二段&补充");
});

test("Wikisource accepts only the allow-listed work when it transcludes the worldwide PD template", async () => {
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    assert.equal(url.searchParams.get("format"), "json");
    assert.equal(url.searchParams.get("maxlag"), "5");

    if (url.searchParams.get("action") !== "parse") {
      throw new Error("Unexpected API request");
    }
    if (url.searchParams.get("prop")?.includes("templates")) {
      assert.equal(url.searchParams.get("redirects"), "1");
      return workTemplateResponse();
    }
    if (url.searchParams.get("page") === RIGHTS_TEMPLATE) {
      return templateBodyResponse();
    }
    throw new Error("Unexpected Wikisource parse request");
  };

  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);
  const books = await adapter.searchBooks("", 1, 20);
  assert.equal(books.length, 1);
  assert.equal(books[0]?.externalId, WORK_TITLE);
  assert.equal(books[0]?.licenseReference, "https://creativecommons.org/licenses/by-sa/4.0/");
  assert.match(books[0]?.attributionText ?? "", /全球公有领域/);
  assert.match(books[0]?.sourceUrl ?? "", /oldid=456/);
});

test("Wikisource rejects a work without the approved per-work copyright template", async () => {
  const fetchMock: typeof fetch = async () => workTemplateResponse([
    { ns: 10, title: "模板:普通作品" }
  ]);
  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);

  await assert.rejects(
    () => adapter.searchBooks("", 1, 20),
    /does not transclude the allow-listed worldwide public-domain template/
  );
});

test("Wikisource rejects the work if the approved template no longer carries the worldwide PD notice", async () => {
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("prop")?.includes("templates")) {
      return workTemplateResponse();
    }
    if (url.searchParams.get("page") === RIGHTS_TEMPLATE) {
      return templateBodyResponse("这是一个没有公有领域声明的版权模板。");
    }
    throw new Error("Unexpected API request");
  };
  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);

  await assert.rejects(
    () => adapter.searchBooks("", 1, 20),
    /template failed its current worldwide rights statement check/
  );
});

test("Wikisource chapter list must contain the complete 120-chapter index", async () => {
  let linkCalls = 0;
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("action") === "parse" &&
        url.searchParams.get("prop")?.includes("templates")) {
      return workTemplateResponse();
    }
    if (url.searchParams.get("action") === "parse" &&
        url.searchParams.get("page") === RIGHTS_TEMPLATE) {
      return templateBodyResponse();
    }
    if (url.searchParams.get("action") === "query") {
      linkCalls += 1;
      return linksResponse();
    }
    throw new Error("Unexpected Wikisource API request");
  };

  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);
  const chapters = await adapter.listChapters(WORK_TITLE);
  assert.equal(chapters.length, 120);
  assert.equal(chapters[0]?.chapterNumber, 1);
  assert.equal(chapters.at(-1)?.chapterNumber, 120);
  assert.equal(linkCalls, 1);
});

test("Wikisource adapter refuses to publish an incomplete chapter index", async () => {
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("action") === "parse" &&
        url.searchParams.get("prop")?.includes("templates")) {
      return workTemplateResponse();
    }
    if (url.searchParams.get("action") === "parse" &&
        url.searchParams.get("page") === RIGHTS_TEMPLATE) {
      return templateBodyResponse();
    }
    if (url.searchParams.get("action") === "query") {
      return linksResponse(119);
    }
    throw new Error("Unexpected Wikisource API request");
  };

  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);
  await assert.rejects(
    () => adapter.listChapters(WORK_TITLE),
    /incomplete \(expected 120, received 119\)/
  );
});

test("Wikisource chapters retain revision-specific source and CC BY-SA attribution", async () => {
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("action") === "parse" &&
        url.searchParams.get("prop")?.includes("templates")) {
      return workTemplateResponse();
    }
    if (url.searchParams.get("action") === "parse" &&
        url.searchParams.get("page") === RIGHTS_TEMPLATE) {
      return templateBodyResponse();
    }
    if (url.searchParams.get("action") === "parse" &&
        url.searchParams.get("page") === `${WORK_TITLE}/第001回`) {
      return chapterBodyResponse();
    }
    throw new Error("Unexpected Wikisource API request");
  };

  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);
  const chapter = await adapter.getChapter(WORK_TITLE, `${WORK_TITLE}/第001回`);
  assert.equal(chapter.chapterNumber, 1);
  assert.match(chapter.content, /话说天下大势/);
  assert.match(chapter.sourceUrl ?? "", /oldid=789/);
  assert.equal(chapter.licenseReference, "https://creativecommons.org/licenses/by-sa/4.0/");
  assert.match(chapter.attributionText ?? "", /CC BY-SA 4.0/);
});
