import type { VideoProvider, VideoSegmentInput, VideoProviderResult } from "./video-provider.js";

type H3TaskStatus = "queued" | "running" | "succeeded" | "failed" | "cancelled";

type H3TaskResponse = {
  task?: {
    status?: H3TaskStatus;
    content?: { url?: string };
    error?: { code?: string; message?: string };
  };
  task_id?: string;
  base_resp?: { status_code?: number; status_msg?: string };
  error?: { message?: string };
};

type H3CreateResponse = { task_id?: string; base_resp?: { status_code?: number; status_msg?: string }; error?: { message?: string } };

export interface VideoMediaStore {
  /** Return a short-lived HTTPS URL readable by MiniMax for this private object. */
  createReadUrl(objectKey: string, userId: string, projectId: string, expiresInSeconds: number): Promise<string>;
  /** Download the temporary provider URL and persist the MP4 under this user's private project path. */
  persistVideoFromUrl(input: { sourceUrl: string; userId: string; projectId: string; segmentId: string; sequence: number; signal?: AbortSignal }): Promise<string>;
  /** Extract and persist the last decodable frame from the stored MP4. */
  extractAndPersistLastFrame(input: { videoObjectKey: string; userId: string; projectId: string; segmentId: string; sequence: number; signal?: AbortSignal }): Promise<string>;
}

export interface MiniMaxH3Options {
  apiKey: string;
  mediaStore: VideoMediaStore;
  baseUrl?: string;
  pollIntervalMs?: number;
  timeoutMs?: number;
  fetchImpl?: typeof fetch;
  sleep?: (ms: number, signal?: AbortSignal) => Promise<void>;
}

const defaultSleep = (ms: number, signal?: AbortSignal) => new Promise<void>((resolve, reject) => {
  if (signal?.aborted) return reject(signal.reason ?? new Error("Aborted"));
  const timer = setTimeout(resolve, ms);
  signal?.addEventListener("abort", () => {
    clearTimeout(timer);
    reject(signal.reason ?? new Error("Aborted"));
  }, { once: true });
});

function assertHttpsUrl(value: string): string {
  const parsed = new URL(value);
  if (parsed.protocol !== "https:") throw new Error("MiniMax media URLs must use HTTPS.");
  return value;
}

function buildPrompt(input: VideoSegmentInput): string {
  const identity = input.characters.map(item => "Character " + item.name + ": " + item.description);
  const locations = input.scenes.map(item => "Scene " + item.name + ": " + item.description);
  const prompt = [
    input.prompt.trim(),
    input.continuityPrompt.trim(),
    input.style.trim() ? "Visual style: " + input.style.trim() : "",
    ...identity,
    ...locations
  ].filter(Boolean).join("\\n\\n");
  if (!prompt.trim()) throw new Error("MiniMax-H3 requires a non-empty prompt.");
  if (prompt.length > 7000) throw new Error("MiniMax-H3 prompt and continuity notes exceed 7000 characters.");
  return prompt;
}

export function buildMiniMaxH3Payload(input: VideoSegmentInput, imageUrls: string[]) {
  if (!Number.isInteger(input.duration) || input.duration < 4 || input.duration > 15) {
    throw new Error("MiniMax-H3 segment duration must be an integer from 4 to 15 seconds.");
  }
  if (imageUrls.length > 9) throw new Error("MiniMax-H3 accepts at most 9 reference images.");
  if (input.previousLastFrameObjectKey && imageUrls.length !== 1) throw new Error("A continuity first frame must be the only image input.");
  const content: Array<Record<string, unknown>> = [{ type: "text", text: buildPrompt(input) }];
  const hasFirstFrame = Boolean(input.previousLastFrameObjectKey);
  if (hasFirstFrame) {
    content.push({ type: "image_url", image_url: { url: imageUrls[0] }, role: "first_frame" });
  } else {
    for (const url of imageUrls) content.push({ type: "image_url", image_url: { url }, role: "reference_image" });
  }
  const ratio = hasFirstFrame ? "adaptive" : input.aspectRatio;
  return {
    model: "MiniMax-H3",
    content,
    resolution: "768P",
    duration: input.duration,
    ratio
  };
}

/**
 * Real H3 provider adapter. It is selected only by the separately configured
 * H3 worker; it never runs in the API process and requires an explicit API key.
 */
export class MiniMaxH3VideoProvider implements VideoProvider {
  readonly name = "minimax-h3";
  private readonly fetchImpl: typeof fetch;
  private readonly baseUrl: string;
  private readonly pollIntervalMs: number;
  private readonly timeoutMs: number;
  private readonly sleep: (ms: number, signal?: AbortSignal) => Promise<void>;

  constructor(private readonly options: MiniMaxH3Options) {
    if (!options.apiKey.trim()) throw new Error("MINIMAX_API_KEY is required.");
    this.fetchImpl = options.fetchImpl ?? fetch;
    this.baseUrl = (options.baseUrl ?? "https://api.minimax.io").replace(/\/+$/, "");
    this.pollIntervalMs = Math.max(1000, options.pollIntervalMs ?? 5000);
    this.timeoutMs = Math.max(30_000, options.timeoutMs ?? 20 * 60_000);
    this.sleep = options.sleep ?? defaultSleep;
  }

  private async request<T>(path: string, init: RequestInit, signal?: AbortSignal): Promise<T> {
    const response = await this.fetchImpl(this.baseUrl + path, {
      ...init,
      headers: {
        authorization: "Bearer " + this.options.apiKey,
        "content-type": "application/json",
        ...(init.headers ?? {})
      },
      signal
    });
    const body = await response.json().catch(() => ({})) as T & { error?: { message?: string }; base_resp?: { status_code?: number; status_msg?: string } };
    if (!response.ok || (body.base_resp?.status_code && body.base_resp.status_code !== 0)) {
      throw new Error(body.error?.message ?? body.base_resp?.status_msg ?? "MiniMax API request failed (" + response.status + ").");
    }
    return body;
  }

  async generate(input: VideoSegmentInput): Promise<VideoProviderResult> {
    const controller = new AbortController();
    const signal = input.signal
      ? AbortSignal.any([input.signal, controller.signal])
      : controller.signal;
    const deadline = setTimeout(() => controller.abort(new Error("MiniMax-H3 generation timed out.")), this.timeoutMs);
    try {
      if (signal.aborted) throw signal.reason ?? new Error("Aborted");
      const referenceKeys = input.previousLastFrameObjectKey
        ? [input.previousLastFrameObjectKey]
        : [...input.characters, ...input.scenes].map(item => item.imageObjectKey).slice(0, 9);
      const imageUrls = await Promise.all(referenceKeys.map(async key =>
        assertHttpsUrl(await this.options.mediaStore.createReadUrl(key, input.userId, input.projectId, 15 * 60))
      ));
      const payload = buildMiniMaxH3Payload(input, imageUrls);
      const created = await this.request<H3CreateResponse>("/v2/video_generation", {
        method: "POST",
        body: JSON.stringify(payload)
      }, signal);
      if (!created.task_id) throw new Error("MiniMax-H3 did not return task_id.");

      const startedAt = Date.now();
      while (Date.now() - startedAt < this.timeoutMs) {
        if (signal.aborted) throw signal.reason ?? new Error("Aborted");
        const result = await this.request<H3TaskResponse>(
          "/v2/query/video_generation/" + encodeURIComponent(created.task_id),
          { method: "GET" },
          signal
        );
        const task = result.task;
        if (!task?.status) throw new Error("MiniMax-H3 task response is missing status.");
        if (task.status === "failed" || task.status === "cancelled") {
          throw new Error(task.error?.message ?? task.error?.code ?? "MiniMax-H3 task " + task.status + ".");
        }
        if (task.status === "succeeded") {
          if (!task.content?.url) throw new Error("MiniMax-H3 succeeded without a video URL.");
          const videoObjectKey = await this.options.mediaStore.persistVideoFromUrl({
            sourceUrl: assertHttpsUrl(task.content.url),
            userId: input.userId,
            projectId: input.projectId,
            segmentId: input.segmentId,
            sequence: input.sequence,
            signal
          });
          const lastFrameObjectKey = await this.options.mediaStore.extractAndPersistLastFrame({
            videoObjectKey,
            userId: input.userId,
            projectId: input.projectId,
            segmentId: input.segmentId,
            sequence: input.sequence,
            signal
          });
          return { status: "COMPLETED", videoObjectKey, lastFrameObjectKey };
        }
        await this.sleep(this.pollIntervalMs, signal);
      }
      throw new Error("MiniMax-H3 task polling timed out.");
    } catch (error) {
      if (signal.aborted) throw signal.reason ?? error;
      return { status: "FAILED", failureMessage: error instanceof Error ? error.message.slice(0, 900) : "MiniMax-H3 generation failed." };
    } finally {
      clearTimeout(deadline);
    }
  }
}
