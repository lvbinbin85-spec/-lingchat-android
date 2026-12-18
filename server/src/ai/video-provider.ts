export type VideoSegmentInput = {
  segmentId: string;
  projectId: string;
  sequence: number;
  duration: number;
  prompt: string;
  continuityPrompt: string;
  attemptCount: number;
  previousLastFrameObjectKey: string | null;
};

export type VideoProviderResult =
  | { status: "FAILED"; failureMessage: string };

export interface VideoProvider {
  readonly name: string;
  generate(input: VideoSegmentInput): Promise<VideoProviderResult>;
}
