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

test("MediaWiki HTML becomes readable text while preserving paragraph breaks", () => {
  const result = mediaWikiHtmlToText(
    "<div><p>第一段&nbsp;正文</p><p>第二段&amp;补充</p><sup class=\"reference\">[1]</sup></div>"
  );
  assert.equal(result, "第一段 正文\n第二段&补充");
});

test("Wikisource adapter only exposes the curated work after worldwide PD proof", async () => {
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    assert.equal(url.searchParams.get("format"), "json");
    assert.equal(url.searchParams.get("maxlag"), "5");

    if (url.searchParams.get("action") === "parse") {
      return jsonResponse({
        parse: {
          title: "三國演義",
          pageid: 123,
          revid: 456,
          text: "<p>此明朝作品在全世界都属于公有领域，因为作者逝世已经超过100年，且作品于1931年1月1日之前出版。</p>"
        }
      });
    }
    throw new Error("Unexpected API request in rights verification test");
  };

  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);
  const books = await adapter.searchBooks("", 1, 20);
  assert.equal(books.length, 1);
  assert.equal(books[0]?.externalId, "三國演義");
  assert.equal(books[0]?.licenseReference, "https://creativecommons.org/licenses/by-sa/4.0/");
  assert.match(books[0]?.attributionText ?? "", /全球公有领域/);
});

test("Wikisource adapter rejects a page without the required worldwide PD statement", async () => {
  const fetchMock: typeof fetch = async () => jsonResponse({
    parse: {
      title: "三國演義",
      pageid: 123,
      revid: 456,
      text: "<p>这是一个普通页面，没有公有领域声明。</p>"
    }
  });
  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);
  await assert.rejects(
    () => adapter.searchBooks("", 1, 20),
    /worldwide public-domain statement/
  );
});

test("Wikisource chapter list must contain the complete 120-chapter index", async () => {
  let call = 0;
  const links = Array.from({ length: 120 }, (_unused, index) => ({
    ns: 0,
    title: `三國演義/第${String(index + 1).padStart(3, "0")}回`
  }));
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    call++;
    if (url.searchParams.get("action") === "parse") {
      return jsonResponse({
        parse: {
          title: "三國演義",
          pageid: 123,
          revid: 456,
          text: "<p>此明朝作品在全世界都属于公有领域，因为作者逝世已经超过100年，且作品于1931年1月1日之前出版。</p>"
        }
      });
    }
    return jsonResponse({
      query: { pages: [{ pageid: 123, title: "三國演義", links }] }
    });
  };
  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);
  const chapters = await adapter.listChapters("三國演義");
  assert.equal(chapters.length, 120);
  assert.equal(chapters[0]?.chapterNumber, 1);
  assert.equal(chapters.at(-1)?.chapterNumber, 120);
  assert.equal(call, 2);
});

test("Wikisource chapters retain revision-specific source and CC BY-SA attribution", async () => {
  const fetchMock: typeof fetch = async (input) => {
    const url = new URL(String(input));
    if (url.searchParams.get("action") === "parse" && url.searchParams.get("page") === "三國演義") {
      return jsonResponse({
        parse: {
          title: "三國演義",
          pageid: 123,
          revid: 456,
          text: "<p>此明朝作品在全世界都属于公有领域，因为作者逝世已经超过100年，且作品于1931年1月1日之前出版。</p>"
        }
      });
    }
    if (url.searchParams.get("action") === "parse") {
      return jsonResponse({
        parse: {
          title: "三國演義/第001回",
          pageid: 124,
          revid: 789,
          text: "<div><p>第一回　宴桃园豪杰三结义</p><p>话说天下大势，分久必合，合久必分。话说天下大势，分久必合，合久必分。话说天下大势，分久必合，合久必分。话说天下大势，分久必合，合久必分。话说天下大势，分久必合，合久必分。话说天下大势，分久必合，合久必分。话说天下大势，分久必合，合久必分。话说天下大势，分久必合，合久必分。话说天下大势，分久必合，合久必分。话说天下大势，分久必合，合久必分。</p></div>"
        }
      });
    }
    throw new Error("Unexpected API request");
  };

  const adapter = new WikisourceOpenClassicsAdapter(fetchMock, 0);
  const chapter = await adapter.getChapter("三國演義", "三國演義/第001回");
  assert.equal(chapter.chapterNumber, 1);
  assert.match(chapter.content, /话说天下大势/);
  assert.match(chapter.sourceUrl ?? "", /oldid=789/);
  assert.equal(chapter.licenseReference, "https://creativecommons.org/licenses/by-sa/4.0/");
  assert.match(chapter.attributionText ?? "", /CC BY-SA 4.0/);
});

