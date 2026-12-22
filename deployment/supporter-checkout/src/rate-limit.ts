// A small per-visitor limit, so no one can use up the Stripe account's API quota (shared with real payers) through
// /recover lookups or by opening checkout sessions in a loop. It lives in memory: per process on a Node host, per
// isolate on Workers, so it is a floor. A host-level limit (README) is the real one.

export type RateLimiter = (bucket: string, visitor: string) => boolean;

const WINDOW_MS = 10 * 60 * 1000;
/** Requests one visitor may make per bucket and window. */
export const LIMITS: Record<string, number> = { recover: 10, checkout: 20 };
const MAX_VISITORS = 10_000;

/** Returns `allow(bucket, visitor)`: true while that visitor is under the bucket's limit for the current window. */
export const createRateLimiter = (
  now: () => number = Date.now,
): RateLimiter => {
  const seen = new Map<string, { start: number; count: number }>();
  return (bucket, visitor) => {
    const key = `${bucket}:${visitor}`;
    const at = now();
    let entry = seen.get(key);
    if (!entry || at - entry.start >= WINDOW_MS) {
      if (seen.size >= MAX_VISITORS) {
        seen.clear();
      }
      entry = { start: at, count: 0 };
      seen.set(key, entry);
    }
    entry.count++;
    return entry.count <= (LIMITS[bucket] ?? Infinity);
  };
};

/** The one limiter a running service shares across requests. */
export const sharedRateLimiter = createRateLimiter();

/**
Who is asking: the client address header set by serve.ts (Node) or Cloudflare. Null on a host that sets neither: then
only the host's own limit applies, rather than one shared count that would lock every payer out together.
*/
export const visitorOf = (request: Request): string | null =>
  request.headers.get('cf-connecting-ip') ?? request.headers.get('x-client-ip');
