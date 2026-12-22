import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import type { TreeNode } from '#lib/utils/tree-utils.ts';
import type { TagResponseDto } from '@immich/sdk';
import type { ActionItem } from '@immich/ui';

/*
The tag explorer (`routes/(user)/tags`) with tags of the same value from several users
(specs/2026-12-12-tag-explorer-same-value-design.md). `GET /tags` lists the caller's own tags and the tags on photos
the caller sees through a space; equal values from different users each come as their own tag, and each carries its
owner as `ownerId`.
*/

/**
The ids of the caller's own tags among `tags`, by `ownerId`. A tag without `ownerId` (an older server) counts as not
the caller's, so edits stay hidden.
*/
export const ownTagIds = (tags: TagResponseDto[]): ReadonlySet<string> => {
  const userId = authManager.authenticated ? authManager.user.id : undefined;
  return new Set(tags.filter(({ ownerId }) => !!userId && ownerId === userId).map(({ id }) => id));
};

/**
The tags in the order `TreeNode.fromTags` needs, which keeps the last tag of each path: within each value the other
users' tags come in reverse server order and the caller's own tag last, so the node carries the caller's own id and
colour when there is one, and otherwise the first other tag's. The order of the values is the server's.
*/
export const orderForExplorer = (tags: TagResponseDto[], ownIds: ReadonlySet<string>): TagResponseDto[] => {
  const byValue = new Map<string, TagResponseDto[]>();
  for (const tag of tags) {
    const group = byValue.get(tag.value);
    if (group) {
      group.push(tag);
    } else {
      byValue.set(tag.value, [tag]);
    }
  }

  return [...byValue.values()].flatMap((group) => [
    ...group.filter(({ id }) => !ownIds.has(id)).reverse(),
    ...group.filter(({ id }) => ownIds.has(id)),
  ]);
};

/** Every listed id of exactly this value, for the timeline's `tagIds`; each id brings its own children. */
export const tagIdsOfValue = (tags: TagResponseDto[], path: string): string[] =>
  tags.filter(({ value }) => value === path).map(({ id }) => id);

/**
Whether a photo with these tags belongs to a timeline asked for `tagId` or any of `tagIds`. `TimelineManager.isExcluded`
asks it when a photo changes and the timeline has a `tagId`, which only the explorer sets.
*/
export const carriesAnyTag = (
  photoTagIds: string[],
  { tagId, tagIds = [] }: { tagId?: string; tagIds?: string[] },
): boolean => photoTagIds.some((id) => id === tagId || tagIds.includes(id));

/** Rename, recolour and delete only on the caller's own tag of the node's value; create unchanged. */
export const explorerTagActions = <T extends { Create: ActionItem; Update: ActionItem; Delete: ActionItem }>(
  actions: T,
  node: TreeNode,
  ownIds: ReadonlySet<string>,
): T => {
  const isOwn = () => !!node.id && ownIds.has(node.id);
  return {
    ...actions,
    Update: { ...actions.Update, $if: () => isOwn() && (actions.Update.$if?.() ?? true) },
    Delete: { ...actions.Delete, $if: () => isOwn() && (actions.Delete.$if?.() ?? true) },
  };
};
