import type {
  NovelProviderAdapter,
  ProviderBook,
  ProviderChapter
} from "./provider-adapter.js";
import { mediaWikiHtmlToText } from "./wikisource-adapter.js";
import { isRecognizedClassicalNovelTitle } from "./wikisource-work-classifier.js";

const WIKISOURCE_API = "https://zh.wikisource.org/w/api.php";
const WIKISOURCE_PAGE = "https://zh.wikisource.org/wiki/";
const WORLDWIDE_PD_TEMPLATES = [
  "模板:明朝作品",
  "模板:明朝作者",
  "模板:清朝作者",
  "模板:北宋作者",
  "模板:唐朝作者",
  "模板:隋朝作者",
  "模板:漢朝作者",
  "模板:東漢作者",
  "模板:曹魏作者",
  "模板:東吳作者",
  "模板:晉朝作者",
  "模板:宋末元初作者",
  "模板:元朝作者",
  "模板:南宋作者",
  "模板:南北朝作者",
  "模板:秦朝作者",
  "模板:東晉作者",
  "模板:西晉作者"
] as const;
const TEMPLATE_INDEX_STATE_KEY = "__wikisourceTemplateIndex";
const CC_BY_SA_4 = "https://creativecommons.org/licenses/by-sa/4.0/";
const CONTACT_USER_AGENT =
  "XiaXiaoJiNovelCatalog/1.0 (https://github.com/lvbinbin85-spec/-lingchat-android) Node.js/22";

type ApiError = { code?: string; info?: string };
type ApiParsePage = {
  title: string;
  revid: number;
  text: string | { "*": string };
  templates?: Array<{ ns: number; title: string }>;
};
type ApiParseResponse = { parse?: ApiParsePage; error?: ApiError };
type ApiEmbeddedInResponse = {
  query?: { embeddedin?: Array<{ title: string }> };
  continue?: Record<string, string>;
  error?: ApiError;
};
type ApiLinksResponse = {
  query?: { pages?: Array<{ title: string; links?: Array<{ ns: number; title: string }> }> };
  continue?: Record<string, string>;
  error?: ApiError;
};
type VerifiedWork = {
  title: string;
  revisionId: number;
  author: string;
  rightsText: string;
};

function delay(milliseconds: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, milliseconds));
}

function pageText(value: string | { "*": string }): string {
  return typeof value === "string" ? value : value["*"];
}

function normalizedTemplateTitle(value: string): string {
  return value.replace(/_/g, " ").trim().replace(/^Template:/i, "模板:");
}

export function extractWikisourceAuthor(renderedText: string): string {
  const normalized = renderedText.replace(/\s+/g, " ");
  const match = /(?:作者|著者|撰者)\s*[：:]\s*([^，,；;。|→\n]{1,48})/.exec(normalized);
  const author = match?.[1]?.trim().split(/\s+/)[0]?.replace(/[：:]$/, "");
  return author && author.length <= 48 ? author : "佚名";
}

function parseChineseNumber(value: string): number | null {
  const digits: Record<string, number> = {
    "零": 0, "〇": 0, "一": 1, "二": 2, "两": 2, "三": 3, "四": 4,
    "五": 5, "六": 6, "七": 7, "八": 8, "九": 9
  };
  const normalized = value.replace(/[０-９]/g, (digit) =>
    String.fromCharCode(digit.charCodeAt(0) - 0xfee0)
  );
  if (/^\d+$/.test(normalized)) {
    const number = Number.parseInt(normalized, 10);
    return Number.isSafeInteger(number) && number > 0 ? number : null;
  }
  let total = 0;
  let section = 0;
  let number = 0;
  for (const character of normalized) {
    if (character in digits) {
      number = digits[character] ?? 0;
      continue;
    }
    const unit = character === "十" ? 10 : character === "百" ? 100 : character === "千" ? 1000 : 0;
    if (!unit) return null;
    section += (number || 1) * unit;
    number = 0;
  }
  total += section + number;
  return Number.isSafeInteger(total) && total > 0 ? total : null;
}

function chapterNumberFromTitle(title: string): number | null {
  const suffix = title.split("/").at(-1)?.trim() ?? "";
  const match =
    /^(?:第)?([0-9０-９零〇一二两三四五六七八九十百千]+)(?:回|章|节|節|卷)$/.exec(suffix) ??
    /^卷([0-9０-９零〇一二两三四五六七八九十百千]+)$/.exec(suffix) ??
    /^Chapter\s+(\d+)$/i.exec(suffix);
  return match ? parseChineseNumber(match[1] ?? "") : null;
}

/**
 * Discovers pages that transclude a curated Wikisource historical-author
 * template carrying the explicit worldwide-public-domain notice. Each page is rechecked before it can enter
 * the importer; merely existing on Wikisource is not enough.
 */
export class WikisourceBatchAdapter implements NovelProviderAdapter {
  readonly key = "wikisource-zh-batch";
  readonly displayName = "维基文库全球公版古典作品";
  readonly kind = "OPEN_LICENSE" as const;

  private lastRequestAt = 0;
  private embeddedContinue: Record<string, string> | null = null;
  private embeddedTemplateIndex = 0;
  private embeddedExhausted = false;
  private cachedPageSize = 0;
  private candidatePages: ProviderBook[][] = [];
  private readonly verified = new Map<string, VerifiedWork>();

  constructor(
    private readonly fetchImpl: typeof fetch = fetch,
    private readonly minRequestIntervalMs = 1200,
    initialContinuation: Record<string, string> | null = null
  ) {
    const savedIndex = Number(initialContinuation?.[TEMPLATE_INDEX_STATE_KEY] ?? "0");
    this.embeddedTemplateIndex =
      Number.isInteger(savedIndex) && savedIndex >= 0 && savedIndex < WORLDWIDE_PD_TEMPLATES.length
        ? savedIndex
        : 0;
    if (initialContinuation) {
      const apiContinuation = { ...initialContinuation };
      delete apiContinuation[TEMPLATE_INDEX_STATE_KEY];
      this.embeddedContinue = Object.keys(apiContinuation).length > 0 ? apiContinuation : null;
    }
    this.embeddedExhausted =
      this.embeddedTemplateIndex >= WORLDWIDE_PD_TEMPLATES.length;
  }

  private async request<T>(params: Record<string, string>): Promise<T> {
    const wait = this.minRequestIntervalMs - (Date.now() - this.lastRequestAt);
    if (wait > 0) await delay(wait);

    const url = new URL(WIKISOURCE_API);
    for (const [key, value] of Object.entries(params)) url.searchParams.set(key, value);
    url.searchParams.set("format", "json");
    url.searchParams.set("formatversion", "2");
    url.searchParams.set("maxlag", "5");
    url.searchParams.set("variant", "zh-hans");

    for (let attempt = 0; attempt < 4; attempt += 1) {
      this.lastRequestAt = Date.now();
      const response = await this.fetchImpl(url, {
        method: "GET",
        headers: {
          Accept: "application/json",
          "User-Agent": CONTACT_USER_AGENT
        },
        signal: AbortSignal.timeout(20000)
      });

      if ((response.status === 429 || response.status === 503) && attempt < 3) {
        const retryAfter = Number(response.headers.get("retry-after") ?? "0");
        const backoff = retryAfter > 0
          ? Math.min(60000, retryAfter * 1000)
          : Math.min(30000, 2000 * (2 ** attempt));
        await delay(backoff);
        continue;
      }
      if (!response.ok) throw new Error(`Wikisource API returned HTTP ${response.status}.`);

      const payload = await response.json() as T & { error?: ApiError };
      if (payload.error) {
        throw new Error(
          `Wikisource API error ${payload.error.code ?? "unknown"}: ${payload.error.info ?? "unknown error"}`
        );
      }
      return payload;
    }
    throw new Error("Wikisource API remained rate limited after retries.");
  }

  private async verifyWork(pageTitle: string): Promise<VerifiedWork> {
    const cached = this.verified.get(pageTitle);
    if (cached) return cached;

    const response = await this.request<ApiParseResponse>({
      action: "parse",
      page: pageTitle,
      redirects: "1",
      prop: "text|revid|templates"
    });
    const parsed = response.parse;
    const approvedTemplate = parsed?.templates?.some((template) =>
      template.ns === 10 &&
      WORLDWIDE_PD_TEMPLATES.includes(
        normalizedTemplateTitle(template.title) as typeof WORLDWIDE_PD_TEMPLATES[number]
      )
    ) === true;
    if (!parsed || !approvedTemplate) {
      throw new Error(`Wikisource rights review failed for ${pageTitle}: worldwide-PD template missing.`);
    }

    const renderedText = mediaWikiHtmlToText(pageText(parsed.text));
    const rightsText = renderedText.replace(/\s+/g, " ");
    const hasWorldwidePd =
      /此.{0,16}作品在全世界都(?:属|屬)于\s*公有领域/.test(rightsText) ||
      /此.{0,16}作品在全世界都(?:属|屬)於\s*公有領域/.test(rightsText);
    const hasAuthorTerm = /作者逝世已(?:经|經)?超过100年/.test(rightsText);
    const hasPublicationTerm = /1931年1月1日之前出版/.test(rightsText);
    if (!hasWorldwidePd || !hasAuthorTerm || !hasPublicationTerm) {
      throw new Error(`Wikisource rights review failed for ${pageTitle}: required worldwide-public-domain terms missing.`);
    }

    const verified: VerifiedWork = {
      title: parsed.title,
      revisionId: parsed.revid,
      author: extractWikisourceAuthor(renderedText),
      rightsText
    };
    this.verified.set(pageTitle, verified);
    return verified;
  }

  private async loadCandidatePage(pageSize: number): Promise<ProviderBook[]> {
    const templateTitle = WORLDWIDE_PD_TEMPLATES[this.embeddedTemplateIndex];
    if (!templateTitle) {
      this.embeddedExhausted = true;
      return [];
    }
    const params: Record<string, string> = {
      action: "query",
      list: "embeddedin",
      eititle: templateTitle,
      einamespace: "0",
      eilimit: String(pageSize)
    };
    if (this.embeddedContinue) Object.assign(params, this.embeddedContinue);

    const result = await this.request<ApiEmbeddedInResponse>(params);
    this.embeddedContinue = result.continue ?? null;
    if (!this.embeddedContinue) {
      this.embeddedTemplateIndex += 1;
    }
    this.embeddedExhausted =
      this.embeddedTemplateIndex >= WORLDWIDE_PD_TEMPLATES.length &&
      this.embeddedContinue === null;

    const titles = (result.query?.embeddedin ?? [])
      .map((item) => item.title)
      .filter((title) => !title.includes("/"));

    const books: ProviderBook[] = [];
    for (const title of titles) {
      // Only curated, clearly identifiable narrative-fiction titles belong in the novel catalogue.
      if (!isRecognizedClassicalNovelTitle(title)) continue;
      try {
        const verified = await this.verifyWork(title);
        const sourceUrl = `${WIKISOURCE_PAGE}${encodeURIComponent(title)}?oldid=${verified.revisionId}`;
        books.push({
          externalId: title,
          title: title.replace(/_/g, " "),
          author: verified.author,
          description:
            "维基文库作品页带有全球公有领域声明；导入前已逐本核对模板、作者保护期与出版时间。原文转录按 CC BY-SA 4.0 保留署名及来源。",
          language: "zh",
          categories: ["中国古典文学", "公版作品"],
          tags: ["维基文库", "古典文学", "公版", "小说"],
          licenseReference: CC_BY_SA_4,
          sourceUrl,
          attributionText:
            `原作《${title}》：维基文库作品页（修订 ${verified.revisionId}）标示全球公有领域。数字转录文本：维基文库，CC BY-SA 4.0；夏小集保留来源链接与署名，并仅调整阅读排版。许可：${CC_BY_SA_4}`
        });
      } catch (error) {
        const message = error instanceof Error ? error.message : String(error);
        if (message.includes("rights review failed")) continue;
        throw error;
      }
    }
    return books;
  }

  async searchBooks(query: string, page: number, pageSize: number): Promise<ProviderBook[]> {
    if (!Number.isInteger(page) || page < 1) throw new Error("Wikisource page must be a positive integer.");
    if (!Number.isInteger(pageSize) || pageSize < 1 || pageSize > 50) {
      throw new Error("Wikisource page size must be between 1 and 50.");
    }
    if (this.cachedPageSize && this.cachedPageSize !== pageSize) {
      this.embeddedContinue = null;
      this.embeddedTemplateIndex = 0;
      this.embeddedExhausted = false;
      this.candidatePages = [];
      this.verified.clear();
    }
    this.cachedPageSize = pageSize;

    while (this.candidatePages.length < page && !this.embeddedExhausted) {
      this.candidatePages.push(await this.loadCandidatePage(pageSize));
    }
    const books = this.candidatePages[page - 1] ?? [];
    const normalizedQuery = query.trim().toLocaleLowerCase();
    if (!normalizedQuery) return books;
    return books.filter((book) =>
      book.title.toLocaleLowerCase().includes(normalizedQuery) ||
      (book.author ?? "").toLocaleLowerCase().includes(normalizedQuery)
    );
  }

  async listChapters(
    externalBookId: string
  ): Promise<Array<Pick<ProviderChapter, "externalId" | "chapterNumber" | "title" | "isFree">>> {
    const work = await this.verifyWork(externalBookId);
    const links: Array<{ ns: number; title: string }> = [];
    let continuation: Record<string, string> | null = null;

    do {
      const params: Record<string, string> = {
        action: "query",
        prop: "links",
        titles: externalBookId,
        plnamespace: "0",
        pllimit: "max"
      };
      if (continuation) Object.assign(params, continuation);
      const response = await this.request<ApiLinksResponse>(params);
      links.push(...(response.query?.pages?.[0]?.links ?? []));
      continuation = response.continue ?? null;
    } while (continuation);

    const chapterByNumber = new Map<number, string>();
    for (const link of links) {
      if (link.ns !== 0 || !link.title.startsWith(`${work.title}/`)) continue;
      const number = chapterNumberFromTitle(link.title);
      if (number !== null) chapterByNumber.set(number, link.title);
    }

    const sorted = [...chapterByNumber.entries()].sort((a, b) => a[0] - b[0]);
    if (sorted.length < 5) {
      throw new Error(`Wikisource work ${externalBookId} has fewer than five numbered chapter pages; manual review required.`);
    }
    const missing: number[] = [];
    for (let expected = 1; expected <= sorted.length; expected += 1) {
      if (sorted[expected - 1]?.[0] !== expected) missing.push(expected);
    }
    if (missing.length > 0) {
      throw new Error(
        `Wikisource work ${externalBookId} has an incomplete chapter sequence (missing ${missing.slice(0, 8).join(", ")}); it was not published.`
      );
    }

    return sorted.map(([chapterNumber, title]) => ({
      externalId: title,
      chapterNumber,
      title: title.split("/").at(-1) ?? title,
      isFree: true
    }));
  }

  async getChapter(externalBookId: string, externalChapterId: string): Promise<ProviderChapter> {
    const work = await this.verifyWork(externalBookId);
    const chapterNumber = chapterNumberFromTitle(externalChapterId);
    if (
      chapterNumber === null ||
      !externalChapterId.startsWith(`${work.title}/`)
    ) {
      throw new Error("Chapter is not part of the rights-verified Wikisource work.");
    }

    const response = await this.request<ApiParseResponse>({
      action: "parse",
      page: externalChapterId,
      prop: "text|revid"
    });
    if (!response.parse) throw new Error(`Wikisource chapter not found: ${externalChapterId}`);
    const content = mediaWikiHtmlToText(pageText(response.parse.text));
    if (content.length < 100) throw new Error(`Wikisource chapter has no usable text: ${externalChapterId}`);

    const sourceUrl =
      `${WIKISOURCE_PAGE}${encodeURIComponent(externalChapterId)}?oldid=${response.parse.revid}`;
    return {
      externalId: externalChapterId,
      chapterNumber,
      title: externalChapterId.split("/").at(-1) ?? externalChapterId,
      content,
      isFree: true,
      sourceUrl,
      licenseReference: CC_BY_SA_4,
      attributionText:
        `原作《${externalBookId}》：维基文库作品页（修订 ${work.revisionId}）标示全球公有领域。章节数字转录：${sourceUrl}，CC BY-SA 4.0。许可：${CC_BY_SA_4}`
    };
  }

  get continuationState(): Record<string, string> | null {
    if (this.embeddedExhausted) return null;
    const state = this.embeddedContinue ? { ...this.embeddedContinue } : {};
    if (this.embeddedTemplateIndex > 0) {
      state[TEMPLATE_INDEX_STATE_KEY] = String(this.embeddedTemplateIndex);
    }
    return Object.keys(state).length > 0 ? state : null;
  }

  get hasMoreCandidatePages(): boolean {
    return !this.embeddedExhausted;
  }
}
