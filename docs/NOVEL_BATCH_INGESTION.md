# Wikisource batch catalog ingestion

This importer expands the Chinese Wikisource source beyond the original one-book allow-list. It is deliberately limited to works that transclude `模板:明朝作品` and whose rendered work page still contains all three rights statements:

- worldwide public-domain status;
- the author's protection term has expired by more than 100 years;
- publication before 1931-01-01.

A page hosted on Wikisource is not, by itself, sufficient evidence. The adapter checks the page template and rights text for each candidate before returning it to the importer.

## Run a small batch

From the `server` directory after building:

```sh
npm run build
npm run catalog:sync:wikisource-batch
```

The default run imports at most one new book, scans at most ten catalog pages, and requests up to 20 candidate pages per catalog page. Limits can be adjusted with:

- `WIKISOURCE_BATCH_MAX_BOOKS` (1–20; default 1)
- `WIKISOURCE_BATCH_MAX_PAGES` (1–100; default 10)
- `WIKISOURCE_BATCH_PAGE_SIZE` (1–50; default 20)

The adapter waits between Wikisource requests and retries rate-limit responses. Do not raise request volume to work around source limits.

## Publication safeguards

- Candidate works without the exact worldwide-PD template and visible rights statements are skipped.
- Chapter links must form a continuous numbered sequence of at least five pages. Incomplete works are not published.
- Each chapter is saved as unpublished first. The book and all chapters are made visible only after the complete index and all chapter bodies have been saved and verified.
- Re-running is safe: already-published complete works are skipped; interrupted unpublished imports can be resumed.
- The importer stores source/revision URLs and CC BY-SA 4.0 attribution for the transcription.
- It does not copy cover art. A book cover must have its own verified display permission; the text license does not automatically clear a separate cover image.

## What this does not connect

This is one open-content source adapter, not 10,000 imported books and not a connection to commercial reading platforms. Qimao, Fanqie, Qidian/QQ Reading, Salt Stories, and other paid or ad-supported platforms remain disconnected until the rights holder supplies a valid third-party in-app reading license, metadata/cover display rights, territory terms, and an official feed. No login cookies, DRM bypass, or private app endpoints are used.

Project Gutenberg and Standard Ebooks are tracked separately because their public-domain determinations are U.S.-based and must not be silently treated as worldwide rights. Open Library and Google Books are metadata discovery sources, not a blanket license to import full text.
