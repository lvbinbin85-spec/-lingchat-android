export type VideoSegmentPlanEntry = {
  sequence: number;
  duration: number;
  prompt: string;
  continuityPrompt: string;
};

/**
 * Plans a long-form video as provider-neutral clips of at most 15 seconds.
 * This creates a plan only; it never submits a provider generation request.
 */
export function buildVideoSegmentPlan(prompt: string, totalDuration: number): VideoSegmentPlanEntry[] {
  if (!Number.isInteger(totalDuration) || totalDuration < 5 || totalDuration > 120) {
    throw new RangeError("Video project duration must be an integer between 5 and 120 seconds.");
  }
  const segmentDurations: number[] = [];
  let remaining = totalDuration;
  while (remaining > 0) {
    const duration = Math.min(15, remaining);
    segmentDurations.push(duration);
    remaining -= duration;
  }
  return segmentDurations.map((duration, index) => {
    const sequence = index + 1;
    const total = segmentDurations.length;
    const continuityPrompt = index === 0
      ? "建立本项目的人物、服装、场景和视觉风格基准；为下一段保留清晰、稳定的动作收尾。"
      : "严格延续上一段末帧中的人物身份、脸部特征、发型、服装、道具、场景、光线、色调和运动方向；从上一段动作自然继续，不要重置人物或场景。";
    return {
      sequence,
      duration,
      prompt: prompt + "\n\n分段说明：第 " + sequence + "/" + total + " 段。保持全片角色、服装、场景和镜头风格一致；本段时长约 " + duration + " 秒。",
      continuityPrompt
    };
  });
}
