<script lang="ts">
  import noThumbnailUrl from '#lib/assets/no-thumbnail.png';
  import AssignFaceSidePanel from '#lib/components/faces-page/AssignFaceSidePanel.svelte';
  import SpacePersonPicker from '#lib/gallery/asset-viewer/SpacePersonPicker.svelte';
  import { useAssetSpace } from '#lib/gallery/asset-viewer/asset-space.ts';
  import { faceNaming, type NamingTarget } from '#lib/gallery/asset-viewer/face-naming.svelte.ts';
  import {
    assignFace,
    assignSpaceFace,
    mergePerson,
    mergeSpacePerson,
    namePerson,
    renameSpacePerson,
    type AskSamePerson,
    type NameChoice,
  } from '#lib/gallery/asset-viewer/name-face.ts';
  import { offerVideoFaceCombine } from '#lib/gallery/asset-viewer/video-face-combine-offer.ts';
  import SamePersonModal from '#lib/gallery/people/SamePersonModal.svelte';
  import { getSpaceAssetFacesQuery } from '#lib/gallery/queries/face.query.ts';
  import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
  import { queryClient } from '#lib/queries/client.ts';
  import { getGlobalPersonThumbnailUrl } from '#lib/utils/global-person-route.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { zoomImageToBase64 } from '#lib/utils/people-utils.ts';
  import { refreshAssetPeople } from '#lib/utils/refresh-asset-people.ts';
  import type { AssetFaceResponseDto, AssetResponseDto, PersonResponseDto } from '@immich/sdk';
  import { modalManager, shortcut } from '@immich/ui';
  import { onDestroy, onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  /**
  The person picker opened by "Add a name" in the info panel. A choice is saved at once, unlike in the Edit people
  panel, and the info panel comes back with the name on it.
  */
  type Props = { asset: AssetResponseDto; target: NamingTarget };

  const { asset, target }: Props = $props();

  const assetSpace = useAssetSpace(() => asset);
  const spaceId = $derived(assetSpace.canEditSpacePeople ? assetSpace.spaceId : undefined);
  let isSaving = $state(false);

  // `AssignFaceSidePanel` leaves the edited face's own person out of its list.
  const editedFace = $derived({
    ...target.face,
    person: target.kind === 'person' ? target.person : null,
  } as AssetFaceResponseDto);

  onMount(() => {
    if (target.face) {
      assetViewerManager.setHighlightedFaces([target.face]);
    }
  });

  onDestroy(() => {
    assetViewerManager.clearHighlightedFaces();
    faceNaming.clear();
  });

  // The viewer moved to another asset while the picker was open.
  $effect(() => {
    if (target.assetId !== asset.id) {
      faceNaming.close('cancelled');
    }
  });

  const askSamePerson: AskSamePerson = async ({ name, thumbnailUrl }) => {
    const { face } = target;
    const faceUrl = face && (await zoomImageToBase64(face, asset.id, asset.type, assetViewerManager.imgRef));
    const personUrl =
      target.kind === 'person'
        ? getGlobalPersonThumbnailUrl(target.person, { spaceId: assetSpace.spaceId })
        : noThumbnailUrl;
    // Read as unknown: the modal's own type for the answer is lost through `modalManager`.
    const answer: unknown = await modalManager.show(SamePersonModal, {
      name,
      thumbnailUrl: faceUrl ?? personUrl,
      namesakeThumbnailUrl: thumbnailUrl,
      isMerge: target.kind === 'person',
    });
    return answer as boolean | undefined;
  };

  const write = (choice: NameChoice): Promise<string | undefined> => {
    if (target.kind === 'face') {
      return spaceId
        ? assignSpaceFace(spaceId, target.face.id, choice, askSamePerson)
        : assignFace(target.face.id, choice, askSamePerson);
    }
    if (spaceId) {
      const spacePersonId = target.person.spacePersonId!;
      return 'name' in choice
        ? renameSpacePerson(spaceId, spacePersonId, choice.name, askSamePerson)
        : mergeSpacePerson(spaceId, spacePersonId, choice.person.id);
    }
    return 'name' in choice
      ? namePerson(target.person, choice.name, askSamePerson)
      : mergePerson(target.person, choice.person as PersonResponseDto);
  };

  // Also the guard against a second save: `AssignFaceSidePanel` reports a new person twice.
  const save = async (choice: NameChoice) => {
    if (isSaving) {
      return;
    }
    isSaving = true;

    const { assetId } = target;
    const refreshSpaceId = assetSpace.spaceId;
    const isOwnFace = target.kind === 'face' && !spaceId;
    let personId: string | undefined;
    try {
      personId = await write(choice);
    } catch (error) {
      handleError(error, $t('errors.unable_to_save_name'));
    }
    if (!personId) {
      isSaving = false;
      return;
    }

    try {
      if (spaceId) {
        // Not on screen while the picker is, so a plain invalidation would show the old list until it reloads.
        await queryClient.invalidateQueries({
          queryKey: getSpaceAssetFacesQuery(spaceId, assetId).queryKey,
          refetchType: 'all',
        });
      }
      await refreshAssetPeople(assetId, refreshSpaceId);
    } catch (error) {
      handleError(error, $t('errors.failed_to_load_people'));
    }
    // The viewer may have moved on, or closed the picker, while this was saving.
    if (faceNaming.target === target) {
      faceNaming.close('saved');
    }
    if (isOwnFace) {
      void offerVideoFaceCombine({ assetId, assetType: asset.type, personIds: [personId] });
    }
  };
</script>

<!-- While saving, a merge question may be open on top: Escape answers that one, and the picker stays. -->
<svelte:document
  {@attach shortcut({ shortcut: { key: 'Escape' }, onShortcut: () => !isSaving && faceNaming.close('cancelled') })}
/>

<div aria-busy={isSaving} class={[isSaving && 'pointer-events-none opacity-60']}>
  {#if spaceId}
    <SpacePersonPicker
      {spaceId}
      title={$t('add_a_name')}
      createLabel={target.kind === 'person' ? $t('save') : undefined}
      assetType={asset.type}
      faceId={target.face?.id}
      excludePersonId={target.kind === 'person' ? target.person.spacePersonId : undefined}
      {isSaving}
      onSelect={(person) => save({ person })}
      onCreate={(name) => save({ name })}
      onClose={() => faceNaming.close('cancelled')}
    />
  {:else}
    <AssignFaceSidePanel
      naming={target.kind}
      {editedFace}
      assetId={asset.id}
      assetType={asset.type}
      onClose={() => faceNaming.close('cancelled')}
      onCreatePerson={(_, name) => void (name && save({ name }))}
      onReassign={(person) => void save({ person })}
    />
  {/if}
</div>
