import type {
  NovelProviderAdapter,
  ProviderBook,
  ProviderChapter
} from "./provider-adapter.js";

const WIKISOURCE_API = "https://zh.wikisource.org/w/api.php";
const WIKISOURCE_PAGE = "https://zh.wikisource.org/wiki/";
const PUBLIC_DOMAIN_TEMPLATE_TITLE = "模板:明朝作品";
const WIKISOURCE_TERMS = "https://zh.wikisource.org/wiki/Wikisource:%E7%89%88%E6%9D%83%E4%BF%A1%E6%81%AF/%E5%85%A8%E6%96%87";
const CC_BY_SA_4 = "https://creativecommons.org/licenses/by-sa/4.0/";
const CONTACT_USER_AGENT =
  "XiaXiaoJiNovelCatalog/1.0 (https://github.com/lvbinbin85-spec/-lingchat-android) Node.js/22";

type ApiParsePage = {
  title: string;
  pageid: number;
  revid: number;
  text: string | { "*": string };
};

type ApiParseResponse = {
  parse?: ApiParsePage;
  error?: { code?: string; info?: string };
};

type ApiRightsVerificationResponse = {
  parse?: {
    title: string;
    pageid: number;
    revid: number;
    templates?: Array<{ ns: number; title: string }>;
  };
  error?: { code?: string; info?: string };
};

type ApiPage = {
  pageid?: number;
  title: string;
  links?: Array<{ ns: number; title: string }>;
};

type ApiQueryResponse = {
  query?: { pages?: ApiPage[] };
  continue?: Record<string, string>;
  error?: { code?: string; info?: string };
};

type ParsedPage = {
  title: string;
  revisionId: number;
  text: string;
};

const BOOK = {
  externalId: "三國演義",
  title: "三国演义",
  author: "罗贯中",
  description:
    "明代章回体长篇历史小说。维基文库作品页标示原作全球属于公有领域；数字转录文本依 CC BY-SA 4.0 署名并以相同方式共享。",
  categories: ["中国古典小说", "历史演义", "公版作品"],
  tags: ["三国", "历史", "章回小说"],
  globalPublicDomainProof:
    /此明朝作品在全世界都属于公有领域|此明朝作品在全世界都屬於公有領域/,
  authorTermProof: /作者逝世已经超过100年|作者逝世已經超過100年/,
  publicationTermProof: /1931年1月1日之前出版/
} as const;

function delay(milliseconds: number): Promise<void> {
  return new Promise((resolve) => setTimeout(resolve, milliseconds));
}

function decodeHtmlEntities(value: string): string {
  return value
    .replace(/&nbsp;|&#160;/gi, " ")
    .replace(/&amp;/gi, "&")
    .replace(/&lt;/gi, "<")
    .replace(/&gt;/gi, ">")
    .replace(/&quot;/gi, '"')
    .replace(/&apos;|&#39;/gi, "'")
    .replace(/&#(\d+);/g, (_match, digits: string) =>
      String.fromCodePoint(Number.parseInt(digits, 10))
    )
    .replace(/&#x([0-9a-f]+);/gi, (_match, hex: string) =>
      String.fromCodePoint(Number.parseInt(hex, 16))
    );
}

/** Convert rendered MediaWiki HTML to readable chapter text, not source markup. */
export function mediaWikiHtmlToText(html: string): string {
  return decodeHtmlEntities(
    html
      .replace(/<script\b[^>]*>[\s\S]*?<\/script>/gi, " ")
      .replace(/<style\b[^>]*>[\s\S]*?<\/style>/gi, " ")
      .replace(/<sup\b[^>]*class=["'][^"']*reference[^"']*["'][^>]*>[\s\S]*?<\/sup>/gi, " ")
      .replace(/<span\b[^>]*class=["'][^"']*(?:mw-editsection|noprint)[^"']*["'][^>]*>[\s\S]*?<\/span>/gi, " ")
      .replace(/<br\s*\/?>/gi, "\n")
      .replace(/<\/(?:p|div|li|h[1-6]|blockquote|tr|section)>/gi, "\n")
      .replace(/<[^>]+>/g, " ")
  )
    .replace(/\u00a0/g, " ")
    .replace(/[\t\f\v ]+/g, " ")
    .replace(/ *\n */g, "\n")
    .replace(/\n{3,}/g, "\n\n")
    .trim();
}

export class WikisourceOpenClassicsAdapter implements NovelProviderAdapter {
  readonly key = "wikisource-zh";
  readonly displayName = "维基文库公版经典";
  readonly kind = "OPEN_LICENSE" as const;

  private lastRequestAt = 0;
  private rightsVerifiedUntil = 0;
  private verifiedBookPage: ParsedPage | null = null;

  constructor(
    private readonly fetchImpl: typeof fetch = fetch,
    private readonly minRequestIntervalMs = 1000
  ) {}

  private async request<T>(params: Record<string, string>): Promise<T> {
    const wait = this.minRequestIntervalMs - (Date.now() - this.lastRequestAt);
    if (wait > 0) await delay(wait);

    const url = new URL(WIKISOURCE_API);
    for (const [key, value] of Object.entries(params)) url.searchParams.set(key, value);
    url.searchParams.set("format", "json");
    url.searchParams.set("formatversion", "2");
    url.searchParams.set("maxlag", "5");
    url.searchParams.set("variant", "zh-hans");

    for (let attempt = 0; attempt < 4; attempt++) {
      this.lastRequestAt = Date.now();
      const response = await this.fetchImpl(url, {
        method: "GET",
        headers: {
          "Accept": "application/json",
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

      if (!response.ok) {
        throw new Error(`Wikisource API returned HTTP ${response.status}.`);
      }

      const payload = await response.json() as T & {
        error?: { code?: string; info?: string };
      };
      if (payload.error) {
        throw new Error(
          `Wikisource API error ${payload.error.code ?? "unknown"}: ${payload.error.info ?? "unknown error"}`
        );
      }
      return payload;
    }

    throw new Error("Wikisource API remained rate limited after retries.");
  }

  private async parsePage(pageTitle: string): Promise<ParsedPage> {
    const result = await this.request<ApiParseResponse>({
      action: "parse",
      page: pageTitle,
      prop: "text|revid",
      disableeditsection: "1"
    });
    if (!result.parse) throw new Error(`Wikisource page not found: ${pageTitle}`);
    const html = typeof result.parse.text === "string"
      ? result.parse.text
      : result.parse.text["*"];
    return {
      title: result.parse.title,
      revisionId: result.parse.revid,
      text: mediaWikiHtmlToText(html)
    };
  }

  /**
   * This first catalog release is deliberately allow-listed to one complete
   * work whose page explicitly states worldwide public-domain status. Do not
   * infer rights solely from a page being hosted on Wikisource.
   */
  private async verifyBookRights(): Promise<ParsedPage> {
    if (this.verifiedBookPage && Date.now() < this.rightsVerifiedUntil) {
      return this.verifiedBookPage;
    }

    // The rendered work page displays its public-domain notice through a
    // transcluded copyright template. Parse the template list for the work
    // itself instead of relying on visible page-body text, which may omit
    // skin/footer template output in the Action API.
    const workMetadata = await this.request<ApiRightsVerificationResponse>({
      action: "parse",
      page: BOOK.externalId,
      redirects: "1",
      prop: "templates|revid"
    });
    const parsedWork = workMetadata.parse;
    const hasApprovedTemplate = parsedWork?.templates?.some((template) => {
      if (template.ns !== 10) return false;
      const title = template.title.replace(/_/g, " ").trim();
      const normalizedTitle = title.replace(/^Template:/i, "模板:");
      return normalizedTitle === PUBLIC_DOMAIN_TEMPLATE_TITLE ||
        normalizedTitle === "明朝作品";
    }) === true;

    if (!parsedWork || !hasApprovedTemplate) {
      throw new Error(
        "Wikisource work does not transclude the allow-listed worldwide public-domain template; it was not imported."
      );
    }

    // Confirm the template's current published wording explicitly states
    // worldwide public-domain status, author death >100 years and the
    // 1931-01-01 publication cutoff. A generic Wikisource site licence alone
    // is not accepted as proof for the work.
    const templatePage = await this.parsePage(PUBLIC_DOMAIN_TEMPLATE_TITLE);
    const templateProof = templatePage.text.replace(/\s+/g, " ");
    const hasGlobalPdStatement = BOOK.globalPublicDomainProof.test(templateProof);
    const hasAuthorTerm = BOOK.authorTermProof.test(templateProof);
    const hasPublicationTerm = BOOK.publicationTermProof.test(templateProof);

    if (!hasGlobalPdStatement || !hasAuthorTerm || !hasPublicationTerm) {
      throw new Error(
        "Wikisource public-domain template failed its current worldwide rights statement check; it was not imported."
      );
    }

    const verifiedPage: ParsedPage = {
      title: parsedWork.title,
      revisionId: parsedWork.revid,
      text: templateProof
    };
    this.verifiedBookPage = verifiedPage;
    this.rightsVerifiedUntil = Date.now() + 6 * 60 * 60 * 1000;
    return verifiedPage;
  }

  async searchBooks(query: string, page: number, pageSize: number): Promise<ProviderBook[]> {
    if (page > 1 || pageSize < 1) return [];
    const normalizedQuery = query.trim().toLocaleLowerCase();
    if (
      normalizedQuery &&
      !BOOK.title.toLocaleLowerCase().includes(normalizedQuery) &&
      !BOOK.author.toLocaleLowerCase().includes(normalizedQuery)
    ) {
      return [];
    }

    const rightsPage = await this.verifyBookRights();
    return [{
      externalId: BOOK.externalId,
      title: BOOK.title,
      author: BOOK.author,
      description: BOOK.description,
      language: "zh",
      categories: [...BOOK.categories],
      tags: [...BOOK.tags],
      licenseReference: CC_BY_SA_4,
      sourceUrl: `${WIKISOURCE_PAGE}${encodeURIComponent(BOOK.externalId)}?oldid=${rightsPage.revisionId}`,
      attributionText:
        `原作《${BOOK.title}》：维基文库作品页标示为全球公有领域。数字转录文本：维基文库“${BOOK.externalId}”，CC BY-SA 4.0；保留来源链接和修订版本，夏小集仅调整为适配阅读器的章节排版。许可说明：${CC_BY_SA_4}`
    }];
  }

  async listChapters(externalBookId: string): Promise<Array<Pick<ProviderChapter, "externalId" | "chapterNumber" | "title" | "isFree">>> {
    if (externalBookId !== BOOK.externalId) throw new Error("Unknown Wikisource work.");
    await this.verifyBookRights();

    const response = await this.request<ApiQueryResponse>({
      action: "query",
      prop: "links",
      titles: BOOK.externalId,
      plnamespace: "0",
      pllimit: "max"
    });

    const page = response.query?.pages?.[0];
    if (!page) throw new Error("Wikisource book index page has no links.");

    const chapterLinks = (page.links ?? [])
      .filter((link) => link.ns === 0 && new RegExp(`^${BOOK.externalId}/第\\d{3,}回$`).test(link.title))
      .map((link) => {
        const match = /第(\d+)回$/.exec(link.title);
        return match
          ? { externalId: link.title, chapterNumber: Number.parseInt(match[1] ?? "0", 10), title: link.title.split("/").at(-1) ?? link.title }
          : null;
      })
      .filter((value): value is { externalId: string; chapterNumber: number; title: string } => value !== null)
      .sort((left, right) => left.chapterNumber - right.chapterNumber);

    if (chapterLinks.length !== 120) {
      throw new Error(
        `Wikisource 三国演义 chapter index was incomplete (expected 120, received ${chapterLinks.length}); nothing was published.`
      );
    }

    return chapterLinks.map((chapter) => ({ ...chapter, isFree: true }));
  }

  async getChapter(externalBookId: string, externalChapterId: string): Promise<ProviderChapter> {
    if (externalBookId !== BOOK.externalId) throw new Error("Unknown Wikisource work.");
    if (!new RegExp(`^${BOOK.externalId}/第\\d{3,}回$`).test(externalChapterId)) {
      throw new Error("Chapter is not part of the verified Wikisource work.");
    }

    const bookPage = await this.verifyBookRights();
    const chapterPage = await this.parsePage(externalChapterId);
    if (!chapterPage.text || chapterPage.text.length < 100) {
      throw new Error(`Wikisource chapter has no usable text: ${externalChapterId}`);
    }

    const chapterNumber = Number.parseInt(/第(\d+)回$/.exec(externalChapterId)?.[1] ?? "0", 10);
    const sourceUrl = `${WIKISOURCE_PAGE}${encodeURIComponent(externalChapterId)}?oldid=${chapterPage.revisionId}`;
    const pageTitle = externalChapterId.split("/").at(-1) ?? externalChapterId;

    return {
      externalId: externalChapterId,
      chapterNumber,
      title: pageTitle,
      content: chapterPage.text,
      isFree: true,
      sourceUrl,
      licenseReference: CC_BY_SA_4,
      attributionText:
        `原作《${BOOK.title}》：维基文库作品页（修订 ${bookPage.revisionId}）确认全球公有领域。章节数字转录：${sourceUrl}，CC BY-SA 4.0。夏小集对原文仅作阅读排版整理。许可：${CC_BY_SA_4}`
    };
  }
}
