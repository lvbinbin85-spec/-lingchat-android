import type { VideoProvider, VideoSegmentInput, VideoProviderResult } from "./video-provider.js";

/**
 * Deliberately non-generative mock. It never contacts an external model,
 * uploads fake media, or reports a segment as completed/playable.
 * It exercises claim -> provider failure -> durable retry handling only.
 */
export class MockVideoProvider implements VideoProvider {
  readonly name = "mock-no-charge";

  async generate(input: VideoSegmentInput): Promise<VideoProviderResult> {
    return {
      status: "FAILED",
      failureMessage: "MOCK_PROVIDER: 模拟模式不生成视频文件；此结果仅用于验证任务失败回传与自动重试。"
    };
  }
}
