export class VideoLeaseLostError extends Error {
  constructor(message = "Video segment lease was lost; result submission is blocked.") {
    super(message);
    this.name = "VideoLeaseLostError";
  }
}

/**
 * Keep a claimed segment lease alive while provider work is running.
 * A failed renewal aborts the provider signal and prevents result submission.
 */
export async function runWithLeaseHeartbeat<T>(options: {
  intervalMs: number;
  renew: () => Promise<void>;
  operation: (signal: AbortSignal) => Promise<T>;
}): Promise<T> {
  const controller = new AbortController();
  let leaseLost = false;
  let heartbeatInFlight: Promise<void> | undefined;

  const timer = setInterval(() => {
    if (heartbeatInFlight || leaseLost) return;
    heartbeatInFlight = Promise.resolve()
      .then(options.renew)
      .catch((error: unknown) => {
        leaseLost = true;
        controller.abort(error);
      })
      .finally(() => {
        heartbeatInFlight = undefined;
      });
  }, options.intervalMs);

  try {
    const result = await options.operation(controller.signal);
    if (heartbeatInFlight) await heartbeatInFlight;
    if (leaseLost) throw new VideoLeaseLostError();
    return result;
  } catch (error) {
    if (heartbeatInFlight) await heartbeatInFlight;
    if (leaseLost) throw new VideoLeaseLostError();
    throw error;
  } finally {
    clearInterval(timer);
  }
}
