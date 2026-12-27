<script lang="ts">
  import noThumbnailUrl from '#lib/assets/no-thumbnail.png';
  import ImageThumbnail from '#lib/components/assets/thumbnail/ImageThumbnail.svelte';
  import { faceNaming } from '#lib/gallery/asset-viewer/face-naming.svelte.ts';
  import { getSpaceAssetFacesQuery } from '#lib/gallery/queries/face.query.ts';
  import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
  import { createQuery } from '#lib/queries/client.ts';
  import { zoomImageToBase64 } from '#lib/utils/people-utils.ts';
  import type { AssetFaceResponseDto, AssetResponseDto } from '@immich/sdk';
  import { Button } from '@immich/ui';
  import { t } from 'svelte-i18n';

  /**
  The faces nobody is assigned to, in the People row for whoever may name them
  (specs/2026-12-26-name-faces-from-info-panel-design.md): the asset's owner, or an editor of the space it is viewed in.
  */
  type Props = {
    asset: AssetResponseDto;
    assetFaces: AssetFaceResponseDto[];
    isOwner: boolean;
    canEditSpacePeople: boolean;
    spaceId?: string;
    /** Many people: "Add a name" shrinks with the denser grid. */
    compact: boolean;
  };

  const { asset, assetFaces, isOwner, canEditSpacePeople, spaceId, compact }: Props = $props();

  /** Two rows of the grid; the rest of a crowd waits behind "Show more". */
  const COLLAPSED_COUNT = 6;

  const spaceFaces = createQuery(() => ({
    ...getSpaceAssetFacesQuery(spaceId ?? '', asset.id),
    enabled: !isOwner && canEditSpacePeople && !!spaceId,
  }));

  const area = (face: AssetFaceResponseDto) =>
    ((face.boundingBoxX2 - face.boundingBoxX1) * (face.boundingBoxY2 - face.boundingBoxY1)) /
    (face.imageWidth * face.imageHeight || 1);

  const faces = $derived.by(() => {
    if (!isOwner && !canEditSpacePeople) {
      return [];
    }
    // The biggest first, so the people the photo is of come before passers-by.
    const ungrouped = assetFaces.filter((face) => !face.person).sort((a, b) => area(b) - area(a));
    if (isOwner) {
      return ungrouped;
    }
    // For a member, `GET /faces` also leaves the person off a face whose person the space hides. The space's own list,
    // which only its editors can read, leaves those faces out, so a face has to be ungrouped in both.
    const unnamedInSpace = new Set((spaceFaces.data ?? []).filter((face) => !face.spacePersonId).map(({ id }) => id));
    return ungrouped.filter(({ id }) => unnamedInSpace.has(id));
  });

  const isExpanded = $derived(faceNaming.expandedAssetId === asset.id);
  const shownFaces = $derived(isExpanded ? faces : faces.slice(0, COLLAPSED_COUNT));
</script>

{#snippet thumbnail(face: AssetFaceResponseDto, url: string)}
  <ImageThumbnail
    curve
    shadow
    {url}
    altText=""
    widthStyle="100%"
    highlighted={assetViewerManager.highlightedFaces.some(({ id }) => id === face.id)}
    class="outline-offset-2 outline-immich-primary group-focus-visible:outline-2 dark:outline-immich-dark-primary"
  />
{/snippet}

{#each shownFaces as face, index (face.id)}
  <button
    type="button"
    class="group block w-full text-start outline-none"
    aria-label="{$t('add_a_name')}: {$t('face_unassigned')} {index + 1}"
    data-testid="ungrouped-face"
    onclick={() => faceNaming.open({ kind: 'face', assetId: asset.id, face })}
    onfocus={() => assetViewerManager.setHighlightedFaces([face])}
    onblur={() => assetViewerManager.clearHighlightedFaces()}
    onpointerenter={() => assetViewerManager.setHighlightedFaces([face])}
    onpointerleave={() => assetViewerManager.clearHighlightedFaces()}
    {@attach faceNaming.takeFocus(face.id)}
  >
    {#await zoomImageToBase64(face, asset.id, asset.type, assetViewerManager.imgRef)}
      <div class="aspect-square w-full animate-pulse rounded-xl bg-subtle"></div>
    {:then data}
      {@render thumbnail(face, data ?? noThumbnailUrl)}
    {/await}
    <span class={['mt-1 block font-medium wrap-break-word text-primary group-hover:underline', compact && 'text-xs']}>
      {$t('add_a_name')}
    </span>
  </button>
{/each}

{#if faces.length > COLLAPSED_COUNT}
  <Button
    class="col-span-full"
    size="small"
    color="secondary"
    variant="ghost"
    aria-expanded={isExpanded}
    onclick={() => (faceNaming.expandedAssetId = isExpanded ? undefined : asset.id)}
  >
    {isExpanded ? $t('show_less') : $t('filter_show_more', { values: { count: faces.length - COLLAPSED_COUNT } })}
  </Button>
{/if}
