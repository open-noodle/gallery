<script lang="ts">
  import { type PickerCandidate } from '#lib/gallery/people/PersonPickerGrid.svelte';
  import PersonPickerPanel from '#lib/gallery/people/PersonPickerPanel.svelte';
  import { getSpacePersonThumbnailUrl } from '#lib/utils/global-person-route.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { orderPickerCandidates } from '#lib/utils/people-utils.ts';
  import { normalizeSearchString } from '#lib/utils/string-utils.ts';
  import { AssetTypeEnum, getSpacePeople, type SharedSpacePersonResponseDto } from '@immich/sdk';
  import { Button } from '@immich/ui';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  /**
  The space's people to pick from, or a typed name for a new one. What a choice writes is up to the caller:
  `SpacePersonSidePanel` and `FaceNamePanel` attach a face, and the latter also names a person; `SpaceFixMatchPanel`
  moves the faces of several photos.
  */
  type Props = {
    spaceId: string;
    faceId?: string;
    assetType?: AssetTypeEnum;
    /** Left out of the list: the person being named or corrected. */
    excludePersonId?: string;
    /** A write is in flight: the list becomes a spinner, so a slow write cannot be started twice. */
    isSaving: boolean;
    title?: string;
    createLabel?: string;
    onSelect: (candidate: PickerCandidate) => void;
    onCreate: (name: string) => void;
    onClose: () => void;
  };

  let {
    spaceId,
    faceId,
    assetType,
    excludePersonId,
    isSaving,
    title,
    createLabel = $t('create_person'),
    onSelect,
    onCreate,
    onClose,
  }: Props = $props();

  let people: SharedSpacePersonResponseDto[] = $state([]);
  let isLoading = $state(true);
  /**
  One field, two jobs: it filters the candidate list below AND names the person the create
  button makes. The picker used to offer only the create half, so typing a name that already
  existed matched nothing and the only way to reach that person was to scroll the whole space
  -- reported on #992 as "assigning to an existing person is broken". Its two siblings both
  search too (the owner's `AssignFaceSidePanel` against the server, space-mode `FaceEditor` over its
  own loaded candidates), and the panel is too narrow to carry two text inputs.
  */
  let query = $state('');
  const name = $derived(query.trim());

  onMount(async () => {
    try {
      people = await getSpacePeople({ id: spaceId, withHidden: false });
    } catch (error) {
      handleError(error, $t('errors.cant_get_faces'));
    } finally {
      isLoading = false;
    }
  });

  // `getSpacePeople` already serves named people first, but ordering here too keeps this picker and
  // the owner's reading identically off one helper rather than off the endpoint's ordering holding.
  const candidates: PickerCandidate[] = $derived(
    orderPickerCandidates(
      people
        .filter((person) => person.id !== excludePersonId)
        .map((person) => ({
          id: person.id,
          name: person.name,
          isHidden: person.isHidden,
          thumbnailUrl: getSpacePersonThumbnailUrl({ spaceId, id: person.id }, person.updatedAt),
        })),
    ),
  );

  // Filtered here rather than through the endpoint's own `name` parameter: every candidate the space
  // has is already loaded, so a round trip per keystroke would buy nothing. Same matcher as the
  // space-mode `FaceEditor`, so "angela" finds "Ángela".
  const visibleCandidates = $derived.by(() => {
    const normalizedName = normalizeSearchString(name);
    if (!normalizedName) {
      return candidates;
    }
    return candidates.filter((candidate) => normalizeSearchString(candidate.name).includes(normalizedName));
  });
</script>

<PersonPickerPanel
  {title}
  candidates={visibleCandidates}
  isLoading={isLoading || isSaving}
  emptyLabel={$t('no_people_found')}
  {onSelect}
  {onClose}
  bind:query
  videoFace={faceId && assetType === AssetTypeEnum.Video ? { id: faceId, canEdit: false } : undefined}
>
  {#snippet searchActions()}
    <Button size="small" disabled={!name || isSaving} onclick={() => onCreate(name)}>
      {createLabel}
    </Button>
  {/snippet}
</PersonPickerPanel>
