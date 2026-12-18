export type VideoReferenceInput = {
  name: string;
  description: string;
  imageObjectKey: string;
};

export type VideoSegmentInput = {
  segmentId: string;
  projectId: string;
  userId: string;
  sequence: number;
  duration: number;
  prompt: string;
  continuityPrompt: string;
  attemptCount: number;
  aspectRatio: "16:9" | "9:16" | "1:1";
  style: string;
  characters: VideoReferenceInput[];
  scenes: VideoReferenceInput[];
  previousLastFrameObjectKey: string | null;
  /** Aborted when the worker loses ownership of this segment lease. */
  signal?: AbortSignal;
};

export type VideoProviderResult =
  | { status: "COMPLETED"; videoObjectKey: string; lastFrameObjectKey: string }
  | { status: "FAILED"; failureMessage: string };

export interface VideoProvider {
  readonly name: string;
  generate(input: VideoSegmentInput): Promise<VideoProviderResult>;
}
