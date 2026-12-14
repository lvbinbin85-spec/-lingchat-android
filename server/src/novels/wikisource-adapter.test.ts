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

function workParseResponse(options?: {
  template?: boolean;
  rightsNotice?: string;
}) {
  const notice = options?.rightsNotice ?? RIGHTS_NOTICE;
  const linkedNotice = notice.replace(
    "公有领域",
    '<a href="/wiki/公有领域">公有领域</a>'
  );
  return jsonResponse({
    parse: {
      title: WORK_TITLE,
      pageid: 123,
      revid: 456,
      templates: options?.template === false
        ? [{ ns: 10, title: "模板:普通作品" }]
        : [{ ns: 10, title: RIGHTS_TEMPLATE }],
      // Wikisource wraps the visible notice in a noprint span and links the
      // phrase "公有领域". Text extraction introduces whitespace around links.
      text: `<div><p>《三國演義》</p><span class="noprint">${linkedNotice}</span></div>`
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

function chapterParseResponse() {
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

test("MediaWiki HTML preserves visible noprint rights notices and paragraph breaks", () => {
  const result = mediaWikiHtmlToText(
    '<div><p>第一段&nbsp;正文</p><p>第二段&amp;补充</p><span class="noprint">公有领域说明</span><sup class="reference">[1]</sup></div>'
  );
  assert.equal(result, "第一段 正文\n第二段&补充\n公有领域说明");
});

test("Wikisource accepts the allow-listed work only when its page transcludes the PD template and renders all rights terms", async () => {
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    assert.equal(url.searchParams.get("format"), "json");
    assert.equal(url.searchParams.get("maxlag"), "5");

    if (url.searchParams.get("action") === "parse") {
      assert.equal(url.searchParams.get("page"), WORK_TITLE);
      assert.equal(url.searchParams.get("redirects"), "1");
      assert.match(url.searchParams.get("prop") ?? "", /text/);
      assert.match(url.searchParams.get("prop") ?? "", /revid/);
      assert.match(url.searchParams.get("prop") ?? "", /templates/);
      return workParseResponse();
    }
    throw new Error("Unexpected API request in rights verification test");
  };

  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);
  const books = await adapter.searchBooks("", 1, 20);
  assert.equal(books.length, 1);
  assert.equal(books[0]?.externalId, WORK_TITLE);
  assert.equal(books[0]?.licenseReference, "https://creativecommons.org/licenses/by-sa/4.0/");
  assert.match(books[0]?.attributionText ?? "", /全球公有领域/);
  assert.match(books[0]?.sourceUrl ?? "", /oldid=456/);
});

test("Wikisource rejects a work without the allow-listed worldwide PD template", async () => {
  const fetchMock: typeof fetch = async () => workParseResponse({ template: false });
  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);

  await assert.rejects(
    () => adapter.searchBooks("", 1, 20),
    /does not transclude the allow-listed worldwide public-domain template/
  );
});

test("Wikisource rejects the work if the rendered rights notice omits any required term", async () => {
  const fetchMock: typeof fetch = async () => workParseResponse({
    rightsNotice: "此作品在全世界都属于公有领域。"
  });
  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);

  await assert.rejects(
    () => adapter.searchBooks("", 1, 20),
    /rendered work page did not include the required worldwide public-domain/
  );
});

test("Wikisource chapter list must contain the complete 120-chapter index", async () => {
  let queryCalls = 0;
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("action") === "parse") {
      return workParseResponse();
    }
    if (url.searchParams.get("action") === "query") {
      queryCalls += 1;
      return linksResponse();
    }
    throw new Error("Unexpected Wikisource API request");
  };

  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);
  const chapters = await adapter.listChapters(WORK_TITLE);
  assert.equal(chapters.length, 120);
  assert.equal(chapters[0]?.chapterNumber, 1);
  assert.equal(chapters.at(-1)?.chapterNumber, 120);
  assert.equal(queryCalls, 1);
});

test("Wikisource adapter refuses to publish an incomplete chapter index", async () => {
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("action") === "parse") {
      return workParseResponse();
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
        url.searchParams.get("page") === WORK_TITLE) {
      return workParseResponse();
    }
    if (url.searchParams.get("action") === "parse" &&
        url.searchParams.get("page") === `${WORK_TITLE}/第001回`) {
      return chapterParseResponse();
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
