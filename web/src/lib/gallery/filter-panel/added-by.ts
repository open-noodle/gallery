import { UUID_REGEX } from '#lib/constants.ts';

/** The filter by who added a photo to the library. The server knows the answer; the web app only forwards the choice. */
export const ADDED_BY_URL_PARAM = 'addedBy';

export function applyAddedBy(base: Record<string, unknown>, addedById: string | undefined): void {
  if (addedById) {
    base.addedById = addedById;
  }
}

export function encodeAddedByParam(params: URLSearchParams, addedById: string | undefined): void {
  if (addedById) {
    params.set(ADDED_BY_URL_PARAM, addedById);
  }
}

export function decodeAddedByParam(url: URL): string | undefined {
  const value = url.searchParams.get(ADDED_BY_URL_PARAM);
  return value && UUID_REGEX.test(value) ? value : undefined;
}
