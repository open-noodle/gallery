<script lang="ts">
  import HeaderActionButton from '#lib/components/HeaderActionButton.svelte';
  import OnEvents from '#lib/components/OnEvents.svelte';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { getAssetInfoQuery } from '#lib/queries/asset.query.ts';
  import { executeMutation, queryClient } from '#lib/queries/client.ts';
  import { untagAssetsMutation } from '#lib/queries/tag.query.ts';
  import { Route } from '#lib/route.ts';
  import { getAssetActions } from '#lib/services/asset.service.ts';
  import { buildContextualFilterUrl } from '#lib/utils/filter-target.ts';
  import { type AssetResponseDto } from '@immich/sdk';
  import { Badge, IconButton, Link, Text } from '@immich/ui';
  import { mdiOpenInNew } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import { page } from '$app/state';

  interface Props {
    asset: AssetResponseDto;
    isOwner: boolean;
    /**
    #734: widens the ADD-tag affordance to a space editor. Per-tag REMOVE does not follow this:
    it follows the asset's `removableTagIds`, the tags on this asset the caller owns, which a
    tag's owner may unlink from any asset (`TagService.removeAssets`, `canAlwaysRemove:
    Permission.TagDelete`) and nobody else may. Tags in asset responses carry no owner (`ownerId`
    comes only with `GET /tags`), so the server reports them per reader
    (specs/2026-12-12-tag-remove-own-on-others-photo-design.md). Without the field remove falls
    back to `isOwner`, as before. So the asset's owner sees no remove control on another user's
    tag, which the server would refuse. Defaults to `isOwner` so every call site keeps today's
    behavior unless it explicitly widens editability.
    */
    canEdit?: boolean;
    /**
    R4/E2 — false on a shared link, where there is no timeline to filter. Threaded from
    DetailPanel exactly like `isOwner`. (Tags are already shared-link-suppressed by the section
    gate below; this is belt-and-braces.)
    */
    canFilter?: boolean;
    spaceId?: string;
  }

  let { asset = $bindable(), isOwner, canEdit = isOwner, canFilter = false, spaceId }: Props = $props();
  let effectiveSpaceId = $derived(spaceId || asset.resolvedSpaceId);

  let tags = $derived(asset.tags || []);

  const handleRemove = (tagId: string) =>
    executeMutation(untagAssetsMutation, [{ id: tagId, bulkIdsDto: { ids: [asset.id] } }], {
      onSuccess: () =>
        void queryClient
          .query(getAssetInfoQuery({ id: asset.id, spaceId: effectiveSpaceId }))
          .then((updated) => (asset = updated)),
    });

  const onAssetsTag = async (ids: string[]) => {
    if (ids.includes(asset.id)) {
      asset = await queryClient.query(getAssetInfoQuery({ id: asset.id, spaceId: effectiveSpaceId }));
    }
  };

  const { Tag } = $derived(getAssetActions($t, asset));
</script>

<OnEvents {onAssetsTag} />

<!--
  Tags are read-only metadata: anyone with read access to the asset sees them (#796). Per-tag
  remove follows `removableTagIds` below; "add tag" is gated on `canEdit` (#734: a space editor can add).
  Non-owner non-editors with no tags to show get no empty section; an owner or editor keeps it so
  the "add tag" affordance is always reachable.
-->
{#if !authManager.isSharedLink && (isOwner || canEdit || tags.length > 0)}
  <section class="mt-4 px-4">
    <div class="flex h-10 w-full items-center justify-between text-sm">
      <Text color="muted">{$t('tags')}</Text>
    </div>
    <section class="flex flex-wrap gap-1 pt-2" data-testid="detail-panel-tags">
      {#each tags as tag (tag.id)}
        <Badge
          onClose={(asset.removableTagIds?.includes(tag.id) ?? isOwner) ? () => handleRemove(tag.id) : undefined}
          size="small"
          shape="round"
          translations={{ close: $t('remove_tag') }}
        >
          <!--
            R10 — the tag VALUE stays a link, and stays the FIRST link in this row: the stack
            Playwright spec locates it as `getByTestId('detail-panel-tags').getByRole('link').first()`
            and asserts its text. Only its href changes (E25: the contextual-filter URL, whose tagIds
            REPLACE any active tag filter rather than appending to it). Keeping it an <a> also buys
            middle-click / open-in-new-tab for free. The old /tags navigation moves to the ↗ AFTER it.
          -->
          {#if canFilter}
            <Link
              href={buildContextualFilterUrl(new URL(page.url.href), { tagIds: [tag.id] })}
              aria-label="{$t('filter_by_tag')}: {tag.value}"
              underline={false}
              class="px-2 font-light"
            >
              {tag.value}
            </Link>
            <IconButton
              href={Route.tags({ path: tag.value })}
              icon={mdiOpenInNew}
              aria-label="{$t('view_tag')}: {tag.value}"
              size="small"
              shape="round"
              color="secondary"
              variant="ghost"
            />
          {:else}
            <Link href={Route.tags({ path: tag.value })} underline={false} class="px-2 font-light">
              {tag.value}
            </Link>
          {/if}
        </Badge>
      {/each}
      {#if canEdit}
        <HeaderActionButton action={Tag} />
      {/if}
    </section>
  </section>
{/if}
