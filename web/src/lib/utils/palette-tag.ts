/**
The second line of a tag in the search palette (#915): the parent path of a nested tag, and the owner of a tag
that is someone else's (reached through a space), so tags that share a name can be told apart.
*/
export type PaletteTagFacts = { value?: string; isOthers?: boolean; ownerName?: string };

export const tagParentPath = (value?: string) => (value?.includes('/') ? value.slice(0, value.lastIndexOf('/')) : '');

/** `shared` is the label for someone else's tag whose owner's name is unknown. */
export const tagSubtitle = (tag: PaletteTagFacts, shared: string) =>
  [tagParentPath(tag.value), tag.isOthers ? tag.ownerName || shared : ''].filter(Boolean).join(' · ');
