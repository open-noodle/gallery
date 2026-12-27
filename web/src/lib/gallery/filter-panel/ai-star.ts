/**
AI stars: the photos a model picked as the best (specs/2026-12-27-ai-stars-design.md). Only "picked" is offered, so only
`true` is ever sent.
*/
export const AI_STAR_URL_PARAM = 'aiStars';

/** The request value: `true` when selected, or `undefined`. */
export const aiStarParam = (selected: boolean | undefined): true | undefined => selected === true || undefined;

/** Set `isAiStarred` on a request payload when it is selected. */
export function applyAiStar(base: Record<string, unknown>, selected: boolean | undefined): void {
  if (selected === true) {
    base.isAiStarred = true;
  }
}

export function encodeAiStarParam(params: URLSearchParams, selected: boolean | undefined): void {
  if (selected === true) {
    params.set(AI_STAR_URL_PARAM, 'true');
  }
}

export const decodeAiStarParam = (url: URL): true | undefined =>
  aiStarParam(url.searchParams.get(AI_STAR_URL_PARAM) === 'true');
