import { GetObjectCommand, PutObjectCommand, S3Client } from "@aws-sdk/client-s3";
import { getSignedUrl } from "@aws-sdk/s3-request-presigner";
import { execFile } from "node:child_process";
import { promisify } from "node:util";
import { createReadStream } from "node:fs";
import { mkdtemp, readFile, rm, stat, writeFile } from "node:fs/promises";
import { tmpdir } from "node:os";
import { join } from "node:path";

const execFileAsync = promisify(execFile);
const MAX_VIDEO_BYTES = 250 * 1024 * 1024;

function safeSegment(value: string): string {
  if (!/^[a-zA-Z0-9_-]{1,128}$/.test(value)) throw new Error("Invalid video storage path component.");
  return value;
}

function assertHttps(value: string): string {
  const url = new URL(value);
  if (url.protocol !== "https:") throw new Error("Only HTTPS media URLs are accepted.");
  return value;
}

export class S3VideoMediaStore {
  private readonly client: S3Client;
  private readonly bucket: string;

  constructor(env: NodeJS.ProcessEnv = process.env, private readonly fetchImpl: typeof fetch = fetch) {
    const endpoint = env.AWS_ENDPOINT_URL_S3;
    const accessKeyId = env.AWS_ACCESS_KEY_ID;
    const secretAccessKey = env.AWS_SECRET_ACCESS_KEY;
    const bucket = env.XIA_XIAOJI_STORAGE_BUCKET;
    if (!endpoint || !accessKeyId || !secretAccessKey || !bucket) {
      throw new Error("S3 storage requires AWS_ENDPOINT_URL_S3, AWS_ACCESS_KEY_ID, AWS_SECRET_ACCESS_KEY and XIA_XIAOJI_STORAGE_BUCKET.");
    }
    this.bucket = bucket;
    this.client = new S3Client({
      endpoint,
      region: env.AWS_REGION ?? "ap-southeast-1",
      forcePathStyle: true,
      credentials: { accessKeyId, secretAccessKey }
    });
  }

  private referencePrefix(userId: string, projectId: string): string {
    return "users/" + safeSegment(userId) + "/video-projects/" + safeSegment(projectId) + "/references/";
  }

  private outputPrefix(userId: string, projectId: string, sequence: number): string {
    if (!Number.isInteger(sequence) || sequence < 0 || sequence > 9999) throw new Error("Invalid video segment sequence.");
    return "users/" + safeSegment(userId) + "/video-projects/" + safeSegment(projectId) + "/segments/" + sequence + "/";
  }

  async createReadUrl(objectKey: string, userId: string, projectId: string, expiresInSeconds: number): Promise<string> {
    const prefix = this.referencePrefix(userId, projectId);
    const segmentFramePrefix = "users/" + safeSegment(userId) + "/video-projects/" + safeSegment(projectId) + "/segments/";
    const isReference = objectKey.startsWith(prefix);
    const isPriorFrame = objectKey.startsWith(segmentFramePrefix) && /\/segments\/[0-9]+\/last-frame\.jpg$/.test(objectKey);
    const finalVideoKey = "users/" + safeSegment(userId) + "/video-projects/" + safeSegment(projectId) + "/final.mp4";
    const isFinalVideo = objectKey === finalVideoKey;
    if ((!isReference && !isPriorFrame && !isFinalVideo) || objectKey.includes("..") || objectKey.includes("\\")) {
      throw new Error("Reference object key is outside the private video project namespace.");
    }
    const url = await getSignedUrl(this.client, new GetObjectCommand({ Bucket: this.bucket, Key: objectKey }), {
      expiresIn: Math.min(900, Math.max(60, expiresInSeconds))
    });
    return assertHttps(url);
  }

  async persistVideoFromUrl(input: { sourceUrl: string; userId: string; projectId: string; segmentId: string; sequence: number; signal?: AbortSignal }): Promise<string> {
    const sourceUrl = assertHttps(input.sourceUrl);
    const response = await this.fetchImpl(sourceUrl, { signal: input.signal ? AbortSignal.any([input.signal, AbortSignal.timeout(120_000)]) : AbortSignal.timeout(120_000), redirect: "error" });
    if (!response.ok) throw new Error("Provider video download failed with HTTP " + response.status + ".");
    const contentType = (response.headers.get("content-type") ?? "").split(";")[0]?.trim().toLowerCase();
    if (contentType && contentType !== "video/mp4" && contentType !== "application/octet-stream") {
      throw new Error("Provider output is not an MP4 video.");
    }
    const declaredLength = Number(response.headers.get("content-length") ?? 0);
    if (declaredLength > MAX_VIDEO_BYTES) throw new Error("Provider video exceeds the 250 MB storage limit.");
    const bytes = Buffer.from(await response.arrayBuffer());
    if (bytes.length < 1024 || bytes.length > MAX_VIDEO_BYTES) throw new Error("Provider video size is invalid.");
    const prefix = this.outputPrefix(input.userId, input.projectId, input.sequence);
    const key = prefix + "video.mp4";
    if (input.signal?.aborted) throw input.signal.reason ?? new Error("Aborted");
    await this.client.send(new PutObjectCommand({
      Bucket: this.bucket, Key: key, Body: bytes, ContentType: "video/mp4",
      ContentLength: bytes.length, Metadata: { segmentid: safeSegment(input.segmentId) }
    }), input.signal ? { abortSignal: input.signal } : undefined);
    return key;
  }

  async extractAndPersistLastFrame(input: { videoObjectKey: string; userId: string; projectId: string; segmentId: string; sequence: number; signal?: AbortSignal }): Promise<string> {
    const expectedPrefix = this.outputPrefix(input.userId, input.projectId, input.sequence);
    if (input.videoObjectKey !== expectedPrefix + "video.mp4") throw new Error("Video object key does not match its owner and segment.");
    const object = await this.client.send(new GetObjectCommand({ Bucket: this.bucket, Key: input.videoObjectKey }), input.signal ? { abortSignal: input.signal } : undefined);
    if (!object.Body) throw new Error("Stored video object is empty.");
    const bytes = Buffer.from(await object.Body.transformToByteArray());
    if (bytes.length < 1024 || bytes.length > MAX_VIDEO_BYTES) throw new Error("Stored video size is invalid.");

    const directory = await mkdtemp(join(tmpdir(), "xiaxiaoji-h3-"));
    const inputPath = join(directory, "segment.mp4");
    const framePath = join(directory, "last-frame.jpg");
    try {
      await writeFile(inputPath, bytes, { mode: 0o600 });
      await execFileAsync("ffmpeg", [
        "-hide_banner", "-loglevel", "error", "-sseof", "-1", "-i", inputPath,
        "-frames:v", "1", "-q:v", "2", "-y", framePath
      ], { timeout: 60_000, maxBuffer: 2 * 1024 * 1024, ...(input.signal ? { signal: input.signal } : {}) });
      const frame = await readFile(framePath);
      if (frame.length < 100) throw new Error("FFmpeg did not produce a valid last frame.");
      const key = expectedPrefix + "last-frame.jpg";
      if (input.signal?.aborted) throw input.signal.reason ?? new Error("Aborted");
      await this.client.send(new PutObjectCommand({
        Bucket: this.bucket, Key: key, Body: frame, ContentType: "image/jpeg",
        ContentLength: frame.length, Metadata: { segmentid: safeSegment(input.segmentId) }
      }), input.signal ? { abortSignal: input.signal } : undefined);
      return key;
    } finally {
      await rm(directory, { recursive: true, force: true });
    }
  }

  async mergeProjectSegments(input: { userId: string; projectId: string; segmentObjectKeys: string[] }): Promise<string> {
    if (input.segmentObjectKeys.length < 1 || input.segmentObjectKeys.length > 12) {
      throw new Error("Video project must contain between 1 and 12 completed segments.");
    }
    const directory = await mkdtemp(join(tmpdir(), "xiaxiaoji-project-"));
    const listPath = join(directory, "segments.ffconcat");
    const outputPath = join(directory, "final.mp4");
    const downloaded: string[] = [];
    let totalBytes = 0;
    try {
      for (let index = 0; index < input.segmentObjectKeys.length; index += 1) {
        const expectedKey = this.outputPrefix(input.userId, input.projectId, index + 1) + "video.mp4";
        const key = input.segmentObjectKeys[index];
        if (key !== expectedKey) throw new Error("Video segment order or storage namespace is invalid.");
        const object = await this.client.send(new GetObjectCommand({ Bucket: this.bucket, Key: key }));
        if (!object.Body || object.ContentType !== "video/mp4") throw new Error("A completed segment is missing or is not MP4.");
        const bytes = Buffer.from(await object.Body.transformToByteArray());
        totalBytes += bytes.length;
        if (bytes.length < 1024 || totalBytes > 1024 * 1024 * 1024) throw new Error("Video project segment storage size is invalid.");
        const localPath = join(directory, "segment-" + index + ".mp4");
        await writeFile(localPath, bytes, { mode: 0o600 });
        downloaded.push(localPath);
      }
      const manifest = "ffconcat version 1.0\n" + downloaded.map(path => "file '" + path + "'").join("\n") + "\n";
      await writeFile(listPath, manifest, { mode: 0o600 });
      await execFileAsync("ffmpeg", [
        "-hide_banner", "-loglevel", "error", "-f", "concat", "-safe", "0", "-i", listPath,
        "-map", "0:v:0", "-map", "0:a?", "-c", "copy", "-movflags", "+faststart", "-y", outputPath
      ], { timeout: 10 * 60 * 1000, maxBuffer: 4 * 1024 * 1024 });
      const output = await stat(outputPath);
      if (output.size < 1024 || output.size > 1024 * 1024 * 1024) throw new Error("Merged video output size is invalid.");
      const key = "users/" + safeSegment(input.userId) + "/video-projects/" + safeSegment(input.projectId) + "/final.mp4";
      await this.client.send(new PutObjectCommand({
        Bucket: this.bucket, Key: key, Body: createReadStream(outputPath), ContentType: "video/mp4",
        ContentLength: output.size, Metadata: { projectid: safeSegment(input.projectId) }
      }));
      return key;
    } finally {
      await rm(directory, { recursive: true, force: true });
    }
  }
}
