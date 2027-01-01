import { ownTagIds } from '#lib/gallery/utils/tag-explorer.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { handleError } from '#lib/utils/handle-error.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { upsertTags, type TagResponseDto } from '@immich/sdk';

/** The option shape of `Combobox.svelte` (`ComboBoxOption`), which a .ts module cannot import from a component. */
type TagPickerOption = { id: string; label: string; value: string };

/**
The tag dialog (`$lib/modals/AssetTagModal.svelte`) lists `GET /tags`, which includes other users' tags the caller sees
through a space, but the tag endpoints apply only tags the caller owns
(specs/2026-12-12-tag-picker-own-tag-design.md). So the dialog lists each value once, and on save every picked tag of
another user is resolved into the caller's own namespace with one `PUT /tags` upsert, exactly as the dialog already does
for a typed value, and tagging uses the returned ids. The caller's own tags are told by `ownerId`.

A value is resolvable when the upsert returns it unchanged: the server drops empty path parts, so `A/`, `A//B` and the
empty value would come back changed or not at all. Those keep one option per tag, and the picked id is sent unchanged.
*/
const isResolvable = (value: string) => value !== '' && value.split('/').filter(Boolean).join('/') === value;

/**
One option per resolvable value, at the place of its first tag in the server's order; other tags keep their own. The
option carries the caller's own tag of that value when there is one, so picking a tag the caller just removed takes back
the removal instead of adding another user's tag.
*/
export const tagPickerOptions = (tags: TagResponseDto[]): TagPickerOption[] => {
  const ownIds = ownTagIds(tags);
  const ownIdByValue = new Map(tags.filter(({ id }) => ownIds.has(id)).map(({ id, value }) => [value, id]));
  const seen = new Set<string>();
  const options: TagPickerOption[] = [];
  for (const { id, value } of tags) {
    if (!isResolvable(value)) {
      options.push({ id, label: value, value: id });
      continue;
    }
    if (seen.has(value)) {
      continue;
    }
    seen.add(value);
    const optionId = ownIdByValue.get(value) ?? id;
    options.push({ id: optionId, label: value, value: optionId });
  }
  return options;
};

/**
Resolves the picked tags in `tagsById` to the caller's own tags of the same value and tags through `tagAssets`, the
dialog's save; picked ids that `tagsById` lacks are sent as they are. The upsert answer is matched by value, not by
position. Returns what `tagAssets` returns, or false, after showing the error, when the upsert fails, so nothing is
tagged.
*/
export const tagWithOwnTags = async (
  tagAssets: (assetIds: string[], tagIds: string[]) => Promise<boolean>,
  assetIds: string[],
  pickedIds: string[],
  tagsById: Record<string, Pick<TagResponseDto, 'value'> | undefined>,
): Promise<boolean> => {
  const keptIds: string[] = [];
  const values = new Set<string>();
  const idsByValue = new Map<string, string[]>();
  for (const id of pickedIds) {
    const value = tagsById[id]?.value;
    if (value === undefined || !isResolvable(value)) {
      keptIds.push(id);
      continue;
    }
    values.add(value);
    idsByValue.set(value, [...(idsByValue.get(value) ?? []), id]);
  }

  const resolvedIds: string[] = [];
  if (values.size > 0) {
    let tags: TagResponseDto[];
    try {
      tags = await upsertTags({ tagUpsertDto: { tags: [...values] } });
    } catch (error) {
      const $t = await getFormatter();
      handleError(error, $t('errors.failed_to_tag_assets'));
      return false;
    }

    const ownIdByValue = new Map(tags.map(({ id, value }) => [value, id]));
    for (const value of values) {
      const ownId = ownIdByValue.get(value);
      if (ownId) {
        resolvedIds.push(ownId);
      } else {
        keptIds.push(...(idsByValue.get(value) ?? []));
      }
    }
  }

  return tagAssets(assetIds, [...new Set([...resolvedIds, ...keptIds])]);
};

/**
The tags to untag without those the same save adds. The dialog tags first and untags second, so an own tag that the user
removed and that a picked tag of the same value resolved to would be lost.
*/
export const notAdded = (untagIds: string[], addedIds: string[]): string[] =>
  untagIds.filter((id) => !addedIds.includes(id));

/**
The tags another user owns, by `ownerId`: `tagWithOwnTags` resolves them when they are picked, and the dialog offers no
remove button on one that is on the photo, because the server untags only the caller's own. The caller's own tags, tags
without `ownerId`, and every tag while the caller is not known are left out, so they behave as upstream: picking one
sends its id with no upsert, and it can be removed.
*/
export const othersTagsById = (tags: TagResponseDto[]): Record<string, TagResponseDto> => {
  const userId = authManager.authenticated ? authManager.user.id : undefined;
  return Object.fromEntries(
    tags.filter((tag) => !!userId && !!tag.ownerId && tag.ownerId !== userId).map((tag) => [tag.id, tag]),
  );
};
