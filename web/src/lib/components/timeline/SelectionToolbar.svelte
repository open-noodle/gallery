<script lang="ts">
  import ActionMenuItem from '#lib/components/ActionMenuItem.svelte';
  import ButtonContextMenu from '#lib/components/shared-components/context-menu/ButtonContextMenu.svelte';
  import MenuOption from '#lib/components/shared-components/context-menu/MenuOption.svelte';
  import AssetSelectControlBar from '#lib/components/timeline/AssetSelectControlBar.svelte';
  import DeleteAssets from '#lib/components/timeline/actions/DeleteAssetsAction.svelte';
  import DownloadAction from '#lib/components/timeline/actions/DownloadAction.svelte';
  import RemoveFromSpaceAction from '#lib/components/timeline/actions/RemoveFromSpaceAction.svelte';
  import RotateAction from '#lib/components/timeline/actions/RotateAction.svelte';
  import SelectAllAssets from '#lib/components/timeline/actions/SelectAllAction.svelte';
  import SetVisibilityAction from '#lib/components/timeline/actions/SetVisibilityAction.svelte';
  import ArchiveAction from '#lib/gallery/actions/ArchiveAction.svelte';
  import FavoriteAction from '#lib/gallery/actions/FavoriteAction.svelte';
  import type { OnArchive, OnFavorite } from '#lib/gallery/actions/on-archive.ts';
  import PrivateMarkMenuItems from '#lib/gallery/private-mode/PrivateMarkMenuItems.svelte';
  import AlbumStackBulkActions from '#lib/gallery/stack/AlbumStackBulkActions.svelte';
  import ChangeDate from '#lib/gallery/timeline/actions/ChangeDateAction.svelte';
  import ChangeDescription from '#lib/gallery/timeline/actions/ChangeDescriptionAction.svelte';
  import ChangeLocation from '#lib/gallery/timeline/actions/ChangeLocationAction.svelte';
  import type { AssetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import type {
    AlbumContext,
    CommandContext,
    SelectionCommandContext,
    SpaceContext,
  } from '#lib/managers/command-context-manager.svelte.ts';
  import { getSelectionCapabilities } from '#lib/managers/selection-capabilities.ts';
  import { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
  import { getAssetBulkActions } from '#lib/services/asset.service.ts';
  import type { OnDelete, OnSetVisibility, OnUndoDelete } from '#lib/utils/actions.ts';
  import { resolveEditableAssetIds } from '#lib/utils/asset-editability.ts';
  import {
    AlbumUserRole,
    type AlbumResponseDto,
    type SharedSpaceMemberResponseDto,
    type SharedSpaceResponseDto,
  } from '@immich/sdk';
  import { ActionButton, CommandPaletteDefaultProvider } from '@immich/ui';
  import { mdiAccountMultipleCheckOutline, mdiDotsVertical, mdiImageOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  /**
  Reusable multi-select action bar, gated by the pure `getSelectionCapabilities`
  rule engine (see `$lib/managers/selection-capabilities.ts`). Unlike the
  personal/album/space pages, this component does NOT depend on
  `registerSelectionContext` / `registerAlbumContext` / `registerSpaceContext`
  being called — it derives its own minimal `CommandContext` from explicit
  props + the `assetInteraction` (assetMultiSelectManager) singleton, so it
  also works on surfaces (space-person, space-album) that register none of
  those contexts.
  
  See `specs/2026-07-24-selection-toolbar-consistency-design.md`.
  */
  interface Props {
    /** Absent on surfaces with no timeline behind them — e.g. smart search results. */
    timelineManager?: TimelineManager;
    assetInteraction: AssetMultiSelectManager;
    /** Overrides the timeline-wide select-all. Required when `timelineManager` is absent. */
    onSelectAll?: () => void;
    /** Present on album surfaces (regular album OR space album). */
    album?: AlbumResponseDto;
    /**
    Present on space surfaces (direct space OR space album). `members` drives the #734
    editable-subset fallback (`canEditAsset`'s space derivation) when `POST /assets/editable`
    is unreachable — absent it, the fallback narrows to the owned subset, same as pre-#734.
    */
    space?: { id: string; canWrite: boolean; members?: SharedSpaceMemberResponseDto[] };
    downloadFilename?: string;
    /** Remove-from-album / remove-from-space result handler. */
    onRemove?: (assetIds: string[]) => void;
    /** Cover setter. Absent ⇒ no cover button (e.g. the space-person page passes none). */
    onSetCover?: () => void;
    /** Opens "Fix incorrect match". Absent ⇒ no entry: only a space person's page passes it, to editors. */
    onFixIncorrectMatch?: () => void;
    onFavorite?: OnFavorite;
    onArchive?: OnArchive;
    onVisibilitySet?: OnSetVisibility;
    onAssetDelete?: OnDelete;
    onUndoDelete?: OnUndoDelete;
  }

  let {
    timelineManager,
    assetInteraction,
    onSelectAll,
    album,
    space,
    downloadFilename,
    onRemove,
    onSetCover,
    onFixIncorrectMatch,
    onFavorite,
    onArchive,
    onVisibilitySet,
    onAssetDelete,
    onUndoDelete,
  }: Props = $props();

  const currentUserId = $derived(authManager.authenticated ? authManager.user.id : null);

  // Mirrors registerAlbumContext's isOwner/isEditor derivation in
  // command-context-manager.svelte.ts, applied to the `album` prop directly
  // instead of a registered context.
  const albumCtx = $derived.by((): AlbumContext | null => {
    if (!album) {
      return null;
    }
    const albumUsers = album.albumUsers ?? [];
    const ownerId =
      albumUsers.find(({ role }) => role === AlbumUserRole.Owner)?.user.id ?? albumUsers[0]?.user.id ?? '';
    const isMember = currentUserId !== null && albumUsers.some((u) => u.user.id === currentUserId);
    const isEditor =
      currentUserId !== null &&
      albumUsers.some(
        (u) => u.user.id === currentUserId && (u.role === AlbumUserRole.Owner || u.role === AlbumUserRole.Editor),
      );
    return {
      id: album.id,
      albumName: album.albumName,
      ownerId,
      isOwner: currentUserId !== null && currentUserId === ownerId,
      isEditor,
      isMember,
      raw: album,
    };
  });

  const spaceCtx = $derived.by((): SpaceContext | null => {
    if (!space) {
      return null;
    }
    return {
      id: space.id,
      name: '',
      createdById: '',
      isOwner: false,
      isMember: true,
      canWrite: space.canWrite,
      raw: {} as SharedSpaceResponseDto,
      members: space.members ?? [],
    };
  });

  // #734: which of the selection the caller may edit. `undefined` means unresolved — the
  // canEditMetadata-gated actions below stay hidden until it resolves, rather than popping in
  // late (there's no `disabled` affordance on MenuOption to render a pending state instead).
  // An all-owned selection resolves synchronously, without a request.
  let editableSelectedAssetIds = $state<string[] | undefined>(undefined);

  $effect(() => {
    const assets = assetInteraction.assets;
    const isAllUserOwned = assetInteraction.isAllUserOwned;
    const uid = currentUserId;
    const spaceForFallback = space ? { canWrite: space.canWrite, members: space.members ?? [] } : null;

    if (assets.length === 0) {
      editableSelectedAssetIds = undefined;
      return;
    }

    if (isAllUserOwned) {
      editableSelectedAssetIds = assets.map((asset) => asset.id);
      return;
    }

    // A new (non-all-owned) selection is unresolved until the debounced request lands, or the
    // request rejects and the canEditAsset fallback runs.
    editableSelectedAssetIds = undefined;
    const requestedIds = assets.map((asset) => asset.id);

    const timeoutId = setTimeout(() => {
      void resolveEditableAssetIds(assets, { userId: uid ?? undefined, space: spaceForFallback }).then((ids) => {
        // W-14: the selection may have changed while the request was in flight — apply the
        // response only if it hasn't.
        const currentIds = new Set(assetInteraction.assets.map((asset) => asset.id));
        const selectionUnchanged =
          currentIds.size === requestedIds.length && requestedIds.every((id) => currentIds.has(id));
        if (selectionUnchanged) {
          editableSelectedAssetIds = ids;
        }
      });
    }, 250);

    return () => clearTimeout(timeoutId);
  });

  const selectionCtx = $derived.by((): SelectionCommandContext | null => {
    if (!assetInteraction.selectionActive) {
      return null;
    }
    // `ownedAssets` drives canShare (the share action sends the owned subset), so it must
    // reflect the real selection rather than the empty placeholder it once held.
    const ownedAssets = assetInteraction.ownedAssets;
    return {
      assets: assetInteraction.assets,
      selectedAssetIds: assetInteraction.assets.map((asset) => asset.id),
      ownedAssets,
      ownedSelectedAssetIds: ownedAssets.map((asset) => asset.id),
      canAddToAlbum: false,
      canAddToSpace: false,
      isAllUserOwned: assetInteraction.isAllUserOwned,
      isAllFavorite: assetInteraction.isAllFavorite,
      isAllArchived: assetInteraction.isAllArchived,
      isAllTrashed: false,
      editableSelectedAssetIds,
      clearSelection: () => {},
    };
  });

  const ctx = $derived<CommandContext>({
    routeId: null,
    params: {},
    album: albumCtx,
    space: spaceCtx,
    selection: selectionCtx,
    userId: currentUserId,
    isAdmin: authManager.authenticated && authManager.user.isAdmin,
  });

  const tagsEnabled = $derived(authManager.authenticated && authManager.preferences.tags.enabled);
  const caps = $derived(getSelectionCapabilities(ctx, tagsEnabled));

  // #1018: the same shape for sharing — when the selection reaches beyond what the caller owns and
  // they are a space Owner/Editor, the link is created against the space instead of being narrowed
  // to the owned subset. `caps` encodes the role check; `space` is non-null whenever it is set.
  const shareSpaceId = $derived(caps.shareScopedToSpace ? space?.id : undefined);
</script>

{#if assetInteraction.selectionActive}
  <AssetSelectControlBar>
    {const Actions = $derived(
      getAssetBulkActions($t, undefined, {
        editableSelectedAssetIds,
        shareSpaceId,
        removeFromAlbum: caps.canRemoveFromAlbum && album ? { album, onRemove } : undefined,
      }),
    )}
    <CommandPaletteDefaultProvider name={$t('assets')} actions={Object.values(Actions)} />
    {#if caps.canShare}
      <ActionButton action={Actions.CreateSharedLink} />
    {/if}
    {#if caps.canSelectAll}
      <SelectAllAssets {timelineManager} {assetInteraction} {onSelectAll} />
    {/if}
    {#if caps.canAddToAlbum}
      <ActionButton action={Actions.AddToAlbum} />
    {/if}
    {#if caps.canFavorite}
      <FavoriteAction removeFavorite={assetInteraction.isAllFavorite} {onFavorite} />
    {/if}
    {#if caps.canRemoveFromSpace && space}
      <!-- Top-level (not a menu item): RemoveFromSpaceAction has no `menuItem` variant, and the
           direct-space pages render it top-level today. RemoveFromAlbum stays in the menu below,
           mirroring the album page. A surface only ever has one of the two removes. -->
      <RemoveFromSpaceAction spaceId={space.id} {onRemove} />
    {/if}
    <ButtonContextMenu icon={mdiDotsVertical} title={$t('menu')} offset={{ x: 175, y: 25 }}>
      {#if caps.canDownload}
        <DownloadAction menuItem filename={downloadFilename} />
      {/if}
      {#if onFixIncorrectMatch}
        <MenuOption
          icon={mdiAccountMultipleCheckOutline}
          text={$t('fix_incorrect_match')}
          onClick={() => onFixIncorrectMatch()}
        />
      {/if}
      {#if caps.canEditMetadata}
        <!-- #734: editableSelectedAssetIds is never undefined here — canEditMetadata (hasEditable)
             requires either an all-owned (synchronously resolved) selection or a resolved,
             non-empty editable subset. The `?? []` is defensive only. -->
        <RotateAction editableSelectedAssetIds={editableSelectedAssetIds ?? []} />
        <ChangeDate menuItem editableSelectedAssetIds={editableSelectedAssetIds ?? []} />
        <ChangeDescription menuItem editableSelectedAssetIds={editableSelectedAssetIds ?? []} />
        <ChangeLocation menuItem editableSelectedAssetIds={editableSelectedAssetIds ?? []} />
      {/if}
      {#if caps.canSetVisibility}
        <ArchiveAction menuItem unarchive={assetInteraction.isAllArchived} {onArchive} />
        <PrivateMarkMenuItems />
        {#if onVisibilitySet}
          <SetVisibilityAction menuItem {onVisibilitySet} />
        {/if}
      {/if}
      <!-- Stacking is owner-only filing (server: StackService.create). Album pages only; hidden over search
           results, which the page passes without a timeline. -->
      {#if album && timelineManager && assetInteraction.isAllUserOwned}
        <AlbumStackBulkActions />
      {/if}
      {#if caps.canSetCover && onSetCover}
        {#if album}
          <MenuOption text={$t('set_as_album_cover')} icon={mdiImageOutline} onClick={() => onSetCover?.()} />
        {:else}
          <MenuOption text={$t('set_as_space_cover')} icon={mdiImageOutline} onClick={() => onSetCover?.()} />
        {/if}
      {/if}
      {#if caps.canTag}
        <ActionMenuItem action={Actions.Tag} />
      {/if}
      {#if caps.canRemoveFromAlbum && album}
        <ActionMenuItem action={Actions.RemoveFromAlbum} />
      {/if}
      {#if caps.canDelete && onAssetDelete}
        <DeleteAssets menuItem {onAssetDelete} {onUndoDelete} />
      {/if}
    </ButtonContextMenu>
  </AssetSelectControlBar>
{/if}
