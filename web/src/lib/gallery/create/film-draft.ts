import type { ClipChoice, Pace } from '#lib/gallery/create/film.ts';
import type { FilmShape } from '@immich/sdk';

/** What was changed in the film maker. The music is not in it: that is remembered for every film. */
export type FilmDraft = {
  chosen: string[];
  shape: FilmShape;
  pace: Pace;
  title: string;
  choices: Record<string, ClipChoice>;
  isHeard: boolean;
};

const keyOf = (ids: string[], creationId?: string) => `film-draft:${creationId ?? ids.join(',')}`;

/** What was left unfinished for these photos in this tab, or for this suggestion. */
export const findFilmDraft = (ids: string[], creationId?: string): FilmDraft | undefined => {
  try {
    const draft = JSON.parse(sessionStorage.getItem(keyOf(ids, creationId)) ?? 'null') as FilmDraft | null;
    // A photo can be gone since, or hidden from the suggestion.
    const chosen = draft?.chosen.filter((id) => ids.includes(id)) ?? [];
    return draft && chosen.length > 0 ? { ...draft, chosen } : undefined;
  } catch {
    // Without storage there are no drafts.
  }
};

export const keepFilmDraft = (ids: string[], creationId: string | undefined, draft: FilmDraft) => {
  try {
    sessionStorage.setItem(keyOf(ids, creationId), JSON.stringify(draft));
  } catch {
    // The storage may be full or turned off.
  }
};

export const dropFilmDraft = (ids: string[], creationId?: string) => {
  try {
    sessionStorage.removeItem(keyOf(ids, creationId));
  } catch {
    // Then there is none.
  }
};
