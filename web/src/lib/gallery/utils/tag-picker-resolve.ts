import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { handleError } from '#lib/utils/handle-error.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import { upsertTags, type TagResponseDto } from '@immich/sdk';

/** The option shape of `Combobox.svelte` (`ComboBoxOption`), which a .ts module cannot import from a component. */
type TagPickerOption = { id: string; label: string; value: string };

/**
The tag dialog (`$lib/modals/AssetTagModal.svelte`) lists `GET /tags`, which includes other users' tags the caller sees
through a space, but `PUT /tags/assets` applies only tags the caller owns (specs/2026-12-12-tag-picker-own-tag-design.md).
So the dialog lists each value once, and on submit every picked value is resolved into the caller's own namespace with
one `PUT /tags` upsert, exactly as the dialog already does for a typed value, and tagging uses the returned ids.

A value is resolvable when the upsert returns it unchanged: the server drops empty path parts, so `A/`, `A//B` and the
empty value would come back changed or not at all. Those keep today's behaviour: one option per tag, and the picked id
is sent unchanged.
*/
const isResolvable = (value: string) => value !== '' && value.split('/').filter(Boolean).join('/') === value;

/** One option per resolvable value (the first tag of that value, in the server's order); other tags keep their own. */
export const tagPickerOptions = (tags: Pick<TagResponseDto, 'id' | 'value'>[]): TagPickerOption[] => {
  const seen = new Set<string>();
  const options: TagPickerOption[] = [];
  for (const { id, value } of tags) {
    if (isResolvable(value)) {
      if (seen.has(value)) {
        continue;
      }
      seen.add(value);
    }
    options.push({ id, label: value, value: id });
  }
  return options;
};

/**
Resolves the picked tags to the caller's own tags of the same value and tags with them through `tagAssets`
(`handleTagAssets`, passed in because `$lib/services/asset.service.ts` imports the dialog). The upsert answer is matched
by value, not by position. Returns false, after showing the error, when the upsert fails, so nothing is tagged.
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
The tags `tagWithOwnTags` resolves: those another user owns, by `ownerId`. The caller's own tags, tags without
`ownerId`, and every tag while the caller is not known are left out, so picking them tags with the picked id and needs
no upsert.
*/
export const othersTagsById = (tags: TagResponseDto[]): Record<string, TagResponseDto> => {
  const userId = authManager.authenticated ? authManager.user.id : undefined;
  return Object.fromEntries(
    tags.filter((tag) => !!userId && !!tag.ownerId && tag.ownerId !== userId).map((tag) => [tag.id, tag]),
  );
};
