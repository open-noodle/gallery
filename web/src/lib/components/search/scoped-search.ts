import { normalizeSearchString } from '#lib/utils/string-utils.ts';

/** A choice the in-place search offers: one of the page's own filter options. */
export type ScopedSuggestion = {
  kind: 'person' | 'place' | 'tag';
  id: string;
  label: string;
  thumbnailUrl?: string;
};

export const SCOPED_SUGGESTION_KINDS = ['person', 'place', 'tag'] as const;
const LIMIT_PER_KIND = 4;

/**
What the typed text matches, a few per kind, in the kinds' fixed order. Nothing typed matches nothing, or with
`whenEmpty` everything: the first few of each kind.
*/
export function matchScopedSuggestions(all: ScopedSuggestion[], text: string, whenEmpty = false): ScopedSuggestion[] {
  const needle = normalizeSearchString(text.trim());
  if (!needle && !whenEmpty) {
    return [];
  }
  return SCOPED_SUGGESTION_KINDS.flatMap((kind) =>
    all
      .filter((item) => item.kind === kind && normalizeSearchString(item.label).includes(needle))
      .slice(0, LIMIT_PER_KIND),
  );
}
