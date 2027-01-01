import { albumsByTag } from '#lib/gallery/album/albums-by-tag.ts';
import { getTagAlbumsQuery } from '#lib/gallery/queries/tag.query.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { createQuery } from '#lib/queries/client.ts';
import { getAllTagsQuery } from '#lib/queries/tag.query.ts';
import { normalizeSearchString } from '#lib/utils/string-utils.ts';

// The tag the Albums page is filtered by. Kept outside the page, so it is still set on the way back from an album.
const filter = $state<{ tagId?: string }>({});
eventManager.on({ AuthLogout: () => (filter.tagId = undefined) });

/** The user's tags on albums (specs/2026-12-30-album-tags-design.md). Call it while a component is being set up. */
export const createAlbumTags = () => {
  const enabled = $derived(authManager.authenticated && authManager.preferences.tags.enabled);
  const tagsQuery = createQuery(() => ({ ...getAllTagsQuery(), enabled }));
  const linksQuery = createQuery(() => ({ ...getTagAlbumsQuery(), enabled }));

  // The list also holds other people's tags on photos shared through a Space; those cannot go on an album.
  const tags = $derived(enabled ? (tagsQuery.data ?? []).filter(({ ownerId }) => ownerId === authManager.user.id) : []);
  const links = $derived(linksQuery.data ?? []);
  const albums = $derived(albumsByTag(tags, links));
  const choices = $derived(tags.filter(({ id }) => albums.has(id)));
  // A tag that was deleted, or is on no album any more, filters nothing.
  const selected = $derived(choices.find(({ id }) => id === filter.tagId));

  return {
    get isReady() {
      return enabled && tagsQuery.isSuccess && linksQuery.isSuccess;
    },
    /** All of the user's tags, by path. */
    get all() {
      return tags;
    },
    /** Those that find at least one album. */
    get choices() {
      return choices;
    },
    get selected() {
      return selected;
    },
    select(tagId?: string) {
      filter.tagId = tagId;
    },
    /** The tags put on this album itself. */
    on(albumId: string) {
      return tags.filter(({ id }) => links.some(({ tagId, albumIds }) => tagId === id && albumIds.includes(albumId)));
    },
    has(tagId: string | undefined, albumId: string) {
      return !!tagId && !!albums.get(tagId)?.has(albumId);
    },
    isShown(albumId: string) {
      return !selected || !!albums.get(selected.id)?.has(albumId);
    },
    /** Whether a tag that finds the album has `query` (see normalizeSearchString) in its name. */
    matches(albumId: string, query: string) {
      return choices.some(
        ({ id, value }) => normalizeSearchString(value).includes(query) && !!albums.get(id)?.has(albumId),
      );
    },
  };
};

export type AlbumTags = ReturnType<typeof createAlbumTags>;
