import type { TagAlbumsResponseDto, TagResponseDto } from '@immich/sdk';

/** The albums each tag finds: its own and, like a tag's photos, those of the tags below it. */
export const albumsByTag = (tags: TagResponseDto[], links: TagAlbumsResponseDto[]) => {
  const values = new Map(tags.map(({ id, value }) => [value, id]));
  const own = new Map(links.map(({ tagId, albumIds }) => [tagId, albumIds]));
  const found = new Map<string, Set<string>>();
  for (const { id, value } of tags) {
    const parts = value.split('/');
    for (const albumId of own.get(id) ?? []) {
      for (let length = parts.length; length > 0; length--) {
        const tagId = values.get(parts.slice(0, length).join('/'));
        if (tagId) {
          found.set(tagId, (found.get(tagId) ?? new Set<string>()).add(albumId));
        }
      }
    }
  }
  return found;
};
