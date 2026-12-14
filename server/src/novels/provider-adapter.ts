/**
 * Provider-neutral contracts for the unified novel catalog.
 *
 * Each future source integration must implement this contract and may only
 * publish records after its commercial/open-content permission has been
 * reviewed. The API never exposes provider login sessions or scrape tokens.
 */
export type NovelProviderKind = "OPEN_LICENSE" | "PARTNER_FEED";

export interface ProviderBook {
  externalId: string;
  title: string;
  author?: string | null;
  description?: string | null;
  coverUrl?: string | null;
  language?: string;
  categories?: string[];
  tags?: string[];
  attributionText?: string | null;
  licenseReference: string;
  sourceUrl?: string | null;
}

export interface ProviderChapter {
  externalId: string;
  chapterNumber: number;
  title: string;
  content: string;
  isFree: boolean;
  sourceUrl?: string | null;
  licenseReference?: string | null;
  attributionText?: string | null;
}

export interface NovelProviderAdapter {
  readonly key: string;
  readonly displayName: string;
  readonly kind: NovelProviderKind;
  searchBooks(query: string, page: number, pageSize: number): Promise<ProviderBook[]>;
  listChapters(externalBookId: string): Promise<Array<Pick<ProviderChapter, "externalId" | "chapterNumber" | "title" | "isFree">>>;
  getChapter(externalBookId: string, externalChapterId: string): Promise<ProviderChapter>;
}

export class NovelProviderRegistry {
  private readonly adapters = new Map<string, NovelProviderAdapter>();

  register(adapter: NovelProviderAdapter): void {
    const key = adapter.key.trim().toLowerCase();
    if (!key) throw new Error("Novel provider adapter key is required.");
    if (this.adapters.has(key)) throw new Error(`Novel provider adapter already registered: ${key}`);
    this.adapters.set(key, adapter);
  }

  get(key: string): NovelProviderAdapter | undefined {
    return this.adapters.get(key.trim().toLowerCase());
  }

  list(): NovelProviderAdapter[] {
    return [...this.adapters.values()];
  }
}

export const novelProviderRegistry = new NovelProviderRegistry();
