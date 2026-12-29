<script lang="ts">
  import ImageThumbnail from '#lib/components/assets/thumbnail/ImageThumbnail.svelte';
  import LoadingSpinner from '#lib/components/shared-components/LoadingSpinner.svelte';
  import SpacePersonPicker from '#lib/gallery/asset-viewer/SpacePersonPicker.svelte';
  import { type PickerCandidate } from '#lib/gallery/people/PersonPickerGrid.svelte';
  import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { appendUniqueById, zoomImageToBase64 } from '#lib/utils/people-utils.ts';
  import {
    AssetTypeEnum,
    attachSpacePersonFace,
    createSpacePerson,
    deleteSpaceAssetFace,
    deleteSpacePerson,
    detachSpacePersonFace,
    getSpaceAssetFaces,
    type SpaceAssetFaceResponseDto,
  } from '@immich/sdk';
  import { IconButton, shortcut } from '@immich/ui';
  import { mdiArrowLeftThin, mdiCloseCircle, mdiPencil, mdiTrashCan } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';
  import { linear } from 'svelte/easing';
  import { fly } from 'svelte/transition';

  /**
  The space-flavoured sibling of `PersonSidePanel.svelte` (Slice 8, Task 2). Same job -- name an
  unrecognised face, correct a wrong one -- routed to the shared-space endpoints (spec §6.1-6.4)
  instead of the owner-only person/face endpoints. Unlike the owner panel, every action here is
  immediate (PUT/DELETE), not a batched "Done" -- the space endpoints are already transactional
  per action, so there is nothing to defer.
  */
  interface Props {
    spaceId: string;
    assetId: string;
    assetType: AssetTypeEnum;
    onClose: () => void;
    onRefresh: () => void;
  }

  let { spaceId, assetId, assetType, onClose, onRefresh }: Props = $props();

  let faces: SpaceAssetFaceResponseDto[] | undefined = $state();
  let loadError = $state(false);

  let pickerFaceId: string | undefined = $state();
  let isSavingNewPerson = $state(false);
  let isAttaching = $state(false);

  const thumbnailWidth = '90px';

  const loadFaces = async () => {
    try {
      // Deduped on the way in, though the read returns one row per face: a repeated id throws
      // `each_key_duplicate` in the keyed block below, and Svelte abandons the branch swap when it
      // does -- stranding this panel on its loading spinner, with no error and no way back, which
      // is how a face named in a second space presented in the field (#992). See appendUniqueById,
      // written for the same failure mode on the people grid.
      faces = appendUniqueById([], await getSpaceAssetFaces({ id: spaceId, assetId }));
    } catch (error) {
      handleError(error, $t('errors.cant_get_faces'));
      loadError = true;
    }
  };

  onMount(() => {
    void loadFaces();
  });

  const closePicker = () => (pickerFaceId = undefined);

  const updateFaceRow = (assetFaceId: string, spacePersonId: string | null, spacePersonName: string | null) => {
    faces = faces?.map((f) => (f.id === assetFaceId ? { ...f, spacePersonId, spacePersonName } : f));
  };

  // `isAttaching` swaps the grid for its spinner while the PUT is in flight. Without it a slow
  // write leaves the card sitting there unchanged, which is indistinguishable from a tap that
  // never registered -- how this presented on #992 -- and nothing stops a second impatient tap
  // firing a second attach.
  const attachToPerson = async (face: SpaceAssetFaceResponseDto, candidate: PickerCandidate) => {
    isAttaching = true;
    try {
      await attachSpacePersonFace({ id: spaceId, personId: candidate.id, assetFaceId: face.id });
      updateFaceRow(face.id, candidate.id, candidate.name);
      closePicker();
      onRefresh();
    } catch (error) {
      handleError(error, $t('errors.cant_apply_changes'));
    } finally {
      isAttaching = false;
    }
  };

  // Asked to create a person from a face of somebody who has a name, the server answers with that somebody. So the new
  // person is created without the face and gets it after.
  const createForNamedFace = async (face: SpaceAssetFaceResponseDto, name: string) => {
    const person = await createSpacePerson({ id: spaceId, sharedSpacePersonCreateDto: { name } });
    try {
      await attachSpacePersonFace({ id: spaceId, personId: person.id, assetFaceId: face.id });
    } catch (error) {
      await deleteSpacePerson({ id: spaceId, personId: person.id }).catch(() => {});
      throw error;
    }
    return person;
  };

  const createAndAttach = async (face: SpaceAssetFaceResponseDto, name: string) => {
    isSavingNewPerson = true;
    try {
      const person = await (face.spacePersonName
        ? createForNamedFace(face, name)
        : createSpacePerson({ id: spaceId, sharedSpacePersonCreateDto: { name, assetFaceId: face.id } }));
      updateFaceRow(face.id, person.id, person.name);
      closePicker();
      onRefresh();
    } catch (error) {
      handleError(error, $t('errors.cant_apply_changes'));
    } finally {
      isSavingNewPerson = false;
    }
  };

  const detach = async (face: SpaceAssetFaceResponseDto) => {
    if (!face.spacePersonId) {
      return;
    }
    try {
      await detachSpacePersonFace({ id: spaceId, personId: face.spacePersonId, assetFaceId: face.id });
      updateFaceRow(face.id, null, null);
      onRefresh();
    } catch (error) {
      handleError(error, $t('errors.cant_apply_changes'));
    }
  };

  // Spec §6.6 (Slice 9): deletes the box outright -- unlike `detach` above (which only removes
  // this space's projection row and leaves the box itself intact), this destroys the row for
  // every space holding it. Only offered when `face.isEditorDrawn` -- the server refuses this for
  // a detected face regardless, but the control must never be offered for one.
  const deleteFace = async (face: SpaceAssetFaceResponseDto) => {
    try {
      await deleteSpaceAssetFace({ id: spaceId, assetFaceId: face.id });
      faces = faces?.filter((f) => f.id !== face.id);
      onRefresh();
    } catch (error) {
      handleError(error, $t('errors.cant_apply_changes'));
    }
  };
</script>

<svelte:document
  {@attach shortcut({ shortcut: { key: 'Escape' }, onShortcut: () => (pickerFaceId ? closePicker() : onClose()) })}
/>

<section
  transition:fly={{ x: 360, duration: 100, easing: linear }}
  class="absolute top-0 h-full w-90 overflow-x-hidden bg-light p-2 dark:text-immich-dark-fg"
>
  <div class="flex place-items-center gap-2">
    <IconButton
      shape="round"
      color="secondary"
      variant="ghost"
      icon={mdiArrowLeftThin}
      aria-label={$t('back')}
      onclick={onClose}
    />
    <p class="flex text-lg text-immich-fg dark:text-immich-dark-fg">{$t('edit_faces')}</p>
  </div>

  <div class="p-4 text-sm">
    {#if loadError}
      <div data-testid="space-person-panel-error" role="alert" class="text-center text-danger">
        {$t('errors.something_went_wrong')}
      </div>
    {:else if faces === undefined}
      <div class="flex w-full justify-center">
        <LoadingSpinner />
      </div>
    {:else}
      <div class="mt-4 flex flex-wrap gap-2">
        {#each faces as face (face.id)}
          {const personName = $derived(face.spacePersonName ?? $t('face_unassigned'))}
          <div class="relative h-29 w-24">
            <div class="relative">
              {#await zoomImageToBase64(face, assetId, assetType, assetViewerManager.imgRef)}
                <ImageThumbnail
                  curve
                  shadow
                  url="/src/lib/assets/no-thumbnail.png"
                  altText={personName}
                  title={personName}
                  widthStyle={thumbnailWidth}
                  heightStyle={thumbnailWidth}
                />
              {:then data}
                <ImageThumbnail
                  curve
                  shadow
                  url={data ?? '/src/lib/assets/no-thumbnail.png'}
                  altText={personName}
                  title={personName}
                  widthStyle={thumbnailWidth}
                  heightStyle={thumbnailWidth}
                />
              {/await}
            </div>

            <p class="relative mt-1 truncate font-medium" title={personName}>
              <span class={face.spacePersonName ? '' : 'dark:text-gray-500'}>{personName}</span>
            </p>

            <div class="absolute inset-e-[-3px] top-[-3px] size-5 rounded-full">
              <IconButton
                shape="round"
                color="primary"
                icon={mdiPencil}
                aria-label={$t('select_new_face')}
                size="small"
                class="absolute inset-s-1/2 top-1/2 translate-[-50%] transform"
                onclick={() => (pickerFaceId = face.id)}
              />
            </div>
            {#if face.spacePersonId}
              <div class="absolute inset-e-[-3px] top-8 size-5 rounded-full">
                <IconButton
                  shape="round"
                  color="danger"
                  icon={mdiCloseCircle}
                  aria-label={$t('unassign_face')}
                  size="small"
                  class="absolute inset-s-1/2 top-1/2 translate-[-50%] transform"
                  onclick={() => detach(face)}
                />
              </div>
            {/if}
            {#if face.isEditorDrawn}
              <div class="absolute inset-e-[-3px] top-16 size-5 rounded-full">
                <IconButton
                  shape="round"
                  color="danger"
                  icon={mdiTrashCan}
                  aria-label={$t('delete_face')}
                  size="small"
                  class="absolute inset-s-1/2 top-1/2 translate-[-50%] transform"
                  onclick={() => deleteFace(face)}
                />
              </div>
            {/if}
          </div>
        {/each}
      </div>
    {/if}
  </div>
</section>

{#if pickerFaceId && faces}
  {const activeFace = $derived(faces.find((f) => f.id === pickerFaceId))}
  {#if activeFace}
    <SpacePersonPicker
      {spaceId}
      {assetType}
      faceId={activeFace.id}
      isSaving={isSavingNewPerson || isAttaching}
      onSelect={(candidate) => attachToPerson(activeFace, candidate)}
      onCreate={(name) => createAndAttach(activeFace, name)}
      onClose={closePicker}
    />
  {/if}
{/if}
