<script lang="ts">
  import { clickOutside } from '#lib/actions/click-outside.ts';
  import { listNavigation } from '#lib/actions/list-navigation.ts';
  import { scrollMemoryClearer } from '#lib/actions/scroll-memory.svelte.ts';
  import ActionMenuItem from '#lib/components/ActionMenuItem.svelte';
  import OnEvents from '#lib/components/OnEvents.svelte';
  import ImageThumbnail from '#lib/components/assets/thumbnail/ImageThumbnail.svelte';
  import PersonIndicator from '#lib/components/faces-page/PersonIndicator.svelte';
  import ControlAppBar from '#lib/components/shared-components/ControlAppBar.svelte';
  import ButtonContextMenu from '#lib/components/shared-components/context-menu/ButtonContextMenu.svelte';
  import MenuOption from '#lib/components/shared-components/context-menu/MenuOption.svelte';
  import AssetSelectControlBar from '#lib/components/timeline/AssetSelectControlBar.svelte';
  import Timeline from '#lib/components/timeline/Timeline.svelte';
  import DeleteAssetsAction from '#lib/components/timeline/actions/DeleteAssetsAction.svelte';
  import DownloadAction from '#lib/components/timeline/actions/DownloadAction.svelte';
  import RotateAction from '#lib/components/timeline/actions/RotateAction.svelte';
  import SelectAllAction from '#lib/components/timeline/actions/SelectAllAction.svelte';
  import SetVisibilityAction from '#lib/components/timeline/actions/SetVisibilityAction.svelte';
  import { PersonPageViewMode, QueryParameter, SessionStorageKey } from '#lib/constants.ts';
  import FilteredEmptyState from '#lib/gallery/filtered-timeline/FilteredEmptyState.svelte';
  import FilteredTimeline from '#lib/gallery/filtered-timeline/FilteredTimeline.svelte';
  import { createPersonTimeline } from '#lib/gallery/filtered-timeline/person-timeline.ts';
  import MergeFaceSelector from '#lib/gallery/people/MergeFaceSelector.svelte';
  import PersonSuggestions from '#lib/gallery/people/PersonSuggestions.svelte';
  import { findPeopleNamed } from '#lib/gallery/people/people-search-request.ts';
  import {
    getPersonPageActions,
    getPersonTypeAction,
    isSpaceEditor,
    updatePersonName,
  } from '#lib/gallery/people/person.service.ts';
  import { getAllSpacesQuery } from '#lib/gallery/spaces/space.query.ts';
  import { assetMultiSelectManager } from '#lib/managers/asset-multi-select-manager.svelte.ts';
  import { assetViewerManager } from '#lib/managers/asset-viewer-manager.svelte.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
  import { onResourceDelete } from '#lib/managers/resource-manager.svelte.ts';
  import { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
  import type { TimelineAsset } from '#lib/managers/timeline-manager/types.ts';
  import PersonMergeSuggestionModal from '#lib/modals/PersonMergeSuggestionModal.svelte';
  import { queryClient } from '#lib/queries/client.ts';
  import { Route } from '#lib/route.ts';
  import { getAssetBulkActions } from '#lib/services/asset.service.ts';
  import { getPersonActions } from '#lib/services/person.service.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { websocketEvents } from '#lib/stores/websocket.ts';
  import { getGlobalPersonThumbnailUrl } from '#lib/utils/global-person-route.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { normalizeSearchString } from '#lib/utils/string-utils.ts';
  import { type PersonResponseDto, type PersonStatisticsResponseDto } from '@immich/sdk';
  import {
    ActionButton,
    CommandPaletteDefaultProvider,
    ContextMenuButton,
    LoadingSpinner,
    modalManager,
    toastManager,
    type ActionItem,
  } from '@immich/ui';
  import { mdiAccountMultipleCheckOutline, mdiArrowLeft, mdiDotsVertical } from '@mdi/js';
  import { createQuery } from '@tanstack/svelte-query';
  import { DateTime } from 'luxon';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';
  import { afterNavigate, goto, refreshAll } from '$app/navigation';
  import { page } from '$app/state';
  import EditNameInput from '../../../routes/(user)/people/[personId]/[[photos=photos]]/[[assetId=id]]/EditNameInput.svelte';
  import UnmergeFaceSelector from '../../../routes/(user)/people/[personId]/[[photos=photos]]/[[assetId=id]]/UnmergeFaceSelector.svelte';

  interface Props {
    data: { person: PersonResponseDto; statistics: PersonStatisticsResponseDto };
  }

  let { data }: Props = $props();

  let person = $derived(data.person);
  let thumbnailData = $derived(getScopedThumbnailUrl(person));

  onResourceDelete(
    () => person && `/people/${person.id}`,
    () => void goto(Route.people()),
  );

  let timelineManager = $state<TimelineManager>() as TimelineManager;
  const filtered = createPersonTimeline({
    getPerson: () => data.person,
    getTimelineManager: () => timelineManager,
  });
  const options = $derived(filtered.options);
  // The person's total: the filtered count is in the bar above the photos.
  let numberOfAssets = $derived(
    timelineManager?.isInitialized && !filtered.hasActiveFilters ? timelineManager.assetCount : data.statistics.assets,
  );

  let viewMode: PersonPageViewMode = $state(PersonPageViewMode.VIEW_ASSETS);
  let isEditingName = $state(false);
  let previousRoute = $state<string>(Route.explore());
  let personMerge1: PersonResponseDto | undefined = $state();
  let personMerge2: PersonResponseDto | undefined = $state();
  let potentialMergePeople: PersonResponseDto[] = $state([]);
  let isSuggestionSelectedByUser = $state(false);

  let personName = $derived(person.name ?? '');
  let suggestedPeople: PersonResponseDto[] = $state([]);

  /**
  Save the word used to search people name: for example,
  if searching 'r' and the server returns 15 people with names starting with 'r',
  there's no need to search again people with name starting with 'ri'.
  However, it needs to make a new api request if searching 'r' returns 20 names (arbitrary value, the limit sent back by the server).
  or if the new search word starts with another word / letter
  */
  let isSearchingPeople = $state(false);
  let isRenaming = $state(false);
  let suggestionContainer: HTMLElement | undefined = $state();

  function getScopedThumbnailUrl(person: PersonResponseDto, updatedAt?: string): string {
    return getGlobalPersonThumbnailUrl(person, { updatedAt });
  }

  onMount(() => {
    const action = page.url.searchParams.get(QueryParameter.ACTION);
    const fallbackRoute = page.params.assetId ? Route.viewPerson(data.person) : Route.explore();

    previousRoute = Route.continue(page.url.searchParams.get(QueryParameter.PREVIOUS_ROUTE), fallbackRoute).toString();

    if (action === 'merge') {
      viewMode = PersonPageViewMode.MERGE_PEOPLE;
    }

    return websocketEvents.on('on_person_thumbnail', (personId: string) => {
      if (person.id === personId) {
        thumbnailData = getScopedThumbnailUrl(person, Date.now().toString());
      }
    });
  });

  const handleEscape = async () => {
    if (assetMultiSelectManager.selectionActive) {
      assetMultiSelectManager.clear();
      return;
    }

    await goto(previousRoute);
    return;
  };

  const updateAssetCount = async () => {
    await refreshAll();
  };

  afterNavigate(({ from, shallow, type }) => {
    if (shallow && type === 'goto') return;

    // Prevent setting previousRoute to the current page.
    if (from?.url && from.route.id !== page.route.id) {
      previousRoute = from.url.href;
    }
  });

  const handleUnmerge = (assetIds: string[]) => {
    timelineManager.removeAssets(assetIds);
    assetMultiSelectManager.clear();
    viewMode = PersonPageViewMode.VIEW_ASSETS;
  };

  const handleReassignAssets = () => {
    viewMode = PersonPageViewMode.UNASSIGN_ASSETS;
  };

  const handleMerge = async (person: PersonResponseDto) => {
    await updateAssetCount();
    await handleGoBack();

    data = { ...data, person };
  };

  const handleMergeSuggestion = async (): Promise<{ merged: boolean }> => {
    if (!personMerge1 || !personMerge2) {
      return { merged: false };
    }

    const result = await modalManager.show(PersonMergeSuggestionModal, {
      personToMerge: personMerge1,
      personToBeMergedInto: personMerge2,
      potentialMergePeople,
    });

    if (!result) {
      return { merged: false };
    }

    const [, personToBeMergedInto] = result;

    if (personToBeMergedInto.name !== personName && person.id === personToBeMergedInto.id) {
      await updateName();
      await updateAssetCount();
      return { merged: true };
    }
    await goto(Route.viewPerson(personToBeMergedInto), { replaceState: true });
    return { merged: true };
  };

  const handleSuggestPeople = async (person2: PersonResponseDto) => {
    isEditingName = false;
    if (person.id !== person2.id) {
      potentialMergePeople = [];
      personMerge1 = person;
      personMerge2 = person2;
      isSuggestionSelectedByUser = true;

      await handleMergeSuggestion();
    }
  };

  const updateName = async () => {
    try {
      person = await updatePersonName(person, personName);
      toastManager.primary($t('change_name_successfully'));
    } catch (error) {
      handleError(error, $t('errors.unable_to_save_name'));
    }
  };

  const changeName = async () => {
    viewMode = PersonPageViewMode.VIEW_ASSETS;
    person.name = personName;
    isEditingName = false;

    if (isSuggestionSelectedByUser) {
      // User canceled the merge
      isSuggestionSelectedByUser = false;
      return;
    }

    await updateName();
  };

  const handleCancelEditName = () => {
    isSearchingPeople = false;
    isEditingName = false;
  };

  const handleNameChange = async (name: string) => {
    if (isRenaming) {
      return;
    }
    potentialMergePeople = [];
    personName = name;

    if (person.name === personName) {
      isEditingName = false;
      return;
    }
    if (name === '') {
      await changeName();
      return;
    }

    // Gallery (#1366): the field stays open and busy until the merge lookup returns; a failed lookup still saves.
    isRenaming = true;
    const result = await findPeopleNamed(personName);
    isRenaming = false;
    if (!isEditingName) {
      return; // cancelled with Escape while the lookup ran
    }
    isEditingName = false;

    const normalizedPersonName = normalizeSearchString(personName);
    const existingPerson = result.find(
      ({ name, id }: PersonResponseDto) =>
        normalizeSearchString(name) === normalizedPersonName && id !== person.id && name,
    );
    if (existingPerson) {
      personMerge2 = existingPerson;
      personMerge1 = person;
      potentialMergePeople = result
        .filter(
          (person: PersonResponseDto) =>
            normalizeSearchString(personMerge2?.name ?? '') === normalizeSearchString(person.name) &&
            person.id !== personMerge2?.id &&
            person.id !== personMerge1?.id &&
            !person.isHidden,
        )
        .slice(0, 3);
      const { merged } = await handleMergeSuggestion();
      if (merged) {
        return;
      }
    }
    await changeName();
  };

  const handleGoBack = async () => {
    viewMode = PersonPageViewMode.VIEW_ASSETS;
    if (page.url.searchParams.has(QueryParameter.ACTION)) {
      const url = new URL(page.url.href);
      url.searchParams.delete(QueryParameter.ACTION);
      await goto(url);
    }
  };

  const handleDeleteAssets = async (assetIds: string[]) => {
    timelineManager.removeAssets(assetIds);
    await updateAssetCount();
  };

  const handleUndoDeleteAssets = async (assets: TimelineAsset[]) => {
    timelineManager.upsertAssets(assets);
    await updateAssetCount();
  };

  // Space-person writes need the owner/editor role, read from the spaces list; offered until it says
  // otherwise (the server enforces the role on every write regardless).
  // Leaving the page empties `data` before the component goes, and the query below still reads this then.
  const personSpaceId = $derived(
    person?.primaryProfile?.type === 'space-person' ? person.primaryProfile.spaceId : undefined,
  );
  const spacesQuery = createQuery(
    () => ({ ...getAllSpacesQuery(), enabled: !!personSpaceId }),
    () => queryClient,
  );
  const canEditSpacePerson = $derived(
    !personSpaceId || isSpaceEditor(spacesQuery.data, personSpaceId, authManager.user.id),
  );

  const handleSetVisibility = (assetIds: string[]) => {
    timelineManager.removeAssets(assetIds);
    assetMultiSelectManager.clear();
  };

  const onPersonUpdate = async (response: PersonResponseDto) => {
    if (response.id !== person.id) {
      return;
    }

    if (response.isHidden) {
      await goto(previousRoute);
      return;
    }

    person = response;
  };

  const handlePersonAssetDelete = async ({ id, assetId }: { id: string; assetId: string }) => {
    if (id !== person.id) {
      return;
    }
    timelineManager.removeAssets([assetId]);
    await updateAssetCount();
  };

  const { SetDateOfBirth, Favorite, Unfavorite, HidePerson, ShowPerson } = $derived(
    getPersonActions($t, person, { canEditSpacePerson }),
  );
  const refreshThumbnail = () => (thumbnailData = getScopedThumbnailUrl(person, Date.now().toString()));
  const { SelectRepresentativeFace, SeparateFromGroupedPerson, ChooseFaceAutomatically } = getPersonPageActions($t, {
    getPerson: () => person,
    canEditSpacePerson: () => canEditSpacePerson,
    onPersonUpdate: (updated) => (person = updated),
    onThumbnailUpdate: refreshThumbnail,
  });
  const ChangePersonType = $derived(getPersonTypeAction($t, person, refreshAll));

  const Merge: ActionItem = {
    title: $t('merge_people'),
    icon: mdiAccountMultipleCheckOutline,
    $if: () => canEditSpacePerson,
    onAction: () => {
      viewMode = PersonPageViewMode.MERGE_PEOPLE;
    },
    shortcuts: { key: 'm' },
  };

  const personActionsEnabled = $derived(!assetViewerManager.isViewing && !assetMultiSelectManager.selectionActive);
</script>

<OnEvents
  {onPersonUpdate}
  onPersonAssetDelete={handlePersonAssetDelete}
  onAssetsDelete={updateAssetCount}
  onAssetsArchive={updateAssetCount}
  onAssetsUnarchive={updateAssetCount}
/>
<CommandPaletteDefaultProvider
  name={$t('person')}
  actions={personActionsEnabled
    ? [SelectRepresentativeFace, SetDateOfBirth, HidePerson, ShowPerson, Merge, Favorite, Unfavorite]
    : []}
/>

<main
  class="relative z-0 flex h-dvh flex-col overflow-hidden px-2 pt-(--control-bar-height) md:px-6 md:pt-(--control-bar-height-md)"
  {@attach scrollMemoryClearer({
    routeStartsWith: Route.people(),
    beforeClear: () => {
      sessionStorage.removeItem(SessionStorageKey.INFINITE_SCROLL_PAGE);
    },
  })}
>
  <!-- mt-12 clears the taller ControlAppBar, which exceeds the --control-bar-height padding reserve. On a phone the
       toolbar brings its own space, and is often not there. -->
  <div class="group/person min-h-0 flex-1 md:mt-12">
    <FilteredTimeline
      controller={filtered}
      chrome={viewMode === PersonPageViewMode.VIEW_ASSETS}
      searchResults={{ isShared: false }}
      searchButton={false}
      implicitFilter
      emptyInTimeline
      surface
    >
      <!-- On a phone, back over the gutter of FilteredTimeline: the page has its own. -->
      <div class="h-full max-md:-ms-2">
        {#key person.id}
          <Timeline
            enableRouting={true}
            {person}
            bind:timelineManager
            {options}
            assetInteraction={assetMultiSelectManager}
            onEscape={handleEscape}
            {...filtered.timelineProps}
          >
            {#if viewMode === PersonPageViewMode.VIEW_ASSETS}
              <!-- Person information block -->
              <div
                class="relative p-4 pt-12 group-has-[[data-testid=filter-toolbar-root].flex]/person:max-md:pt-4 sm:px-6"
                {@attach clickOutside({
                  onOutclick: handleCancelEditName,
                  onEscape: isEditingName ? handleCancelEditName : undefined,
                })}
                {@attach listNavigation(suggestionContainer)}
              >
                <div class="flex flex-wrap items-center gap-4" data-testid="person-timeline-header">
                  <section class="flex w-fit place-items-center border-black" data-testid="person-timeline-identity">
                    {#if isEditingName}
                      <EditNameInput
                        {person}
                        bind:suggestedPeople
                        name={person.name ?? ''}
                        bind:isSearchingPeople
                        isBusy={isRenaming}
                        onChange={handleNameChange}
                        {thumbnailData}
                      />
                    {:else}
                      <div class="relative">
                        <button
                          type="button"
                          class="flex items-center justify-center"
                          title={canEditSpacePerson ? $t('edit_name') : undefined}
                          onclick={() => (isEditingName = canEditSpacePerson)}
                        >
                          <div class="@container relative size-13.5">
                            <ImageThumbnail
                              circle
                              shadow
                              url={thumbnailData}
                              altText={person.name}
                              widthStyle="100%"
                              hidden={person.isHidden}
                            />
                            <PersonIndicator {person} />
                          </div>
                          <div class="flex flex-col justify-center px-4 text-start text-primary">
                            <p class="w-40 truncate font-medium">
                              {person.name || (canEditSpacePerson ? $t('add_a_name') : $t('person'))}
                            </p>
                            <p class="text-sm text-gray-500 dark:text-gray-400">
                              {$t('assets_count', { values: { count: numberOfAssets } })}
                            </p>
                            {#if featureFlagsManager.value.peopleStatistics}
                              <p class="text-sm text-gray-500 dark:text-gray-400">
                                {$t('faces_count', { values: { count: data.statistics.faces } })}
                              </p>
                            {/if}
                            {#if person.birthDate}
                              <p class="text-sm text-gray-500 dark:text-gray-400">
                                {$t('person_birthdate', {
                                  values: {
                                    date: DateTime.fromISO(person.birthDate).toLocaleString(
                                      {
                                        month: 'numeric',
                                        day: 'numeric',
                                        year: 'numeric',
                                      },
                                      { locale: $locale },
                                    ),
                                  },
                                })}
                              </p>
                            {/if}
                          </div>
                        </button>
                      </div>
                    {/if}
                  </section>
                </div>
                {#if isEditingName}
                  <div class="absolute z-1 w-64 sm:w-96">
                    {#if isSearchingPeople}
                      <div
                        class="flex h-14 place-items-center rounded-b-lg border border-gray-400 bg-gray-200 p-2 dark:border-immich-dark-gray dark:bg-gray-700"
                      >
                        <div class="flex w-full place-items-center">
                          <LoadingSpinner />
                        </div>
                      </div>
                    {:else}
                      <div bind:this={suggestionContainer}>
                        {#each suggestedPeople as person, index (person.id)}
                          <button
                            type="button"
                            class="flex h-14 w-full place-items-center border border-gray-200 bg-gray-100 p-2 hover:bg-gray-300 focus:bg-gray-300 dark:border-immich-dark-gray dark:bg-gray-700 hover:dark:bg-[#232932] focus:dark:bg-[#232932] {index ===
                            suggestedPeople.length - 1
                              ? 'rounded-b-lg border-b'
                              : ''}"
                            onclick={() => handleSuggestPeople(person)}
                          >
                            <ImageThumbnail
                              circle
                              shadow
                              url={getGlobalPersonThumbnailUrl(person)}
                              altText={person.name}
                              widthStyle="2rem"
                              heightStyle="2rem"
                            />
                            <p class="ms-4 text-gray-700 dark:text-gray-100">{person.name}</p>
                          </button>
                        {/each}
                      </div>
                    {/if}
                  </div>
                {/if}
              </div>
              <PersonSuggestions {person} {canEditSpacePerson} {thumbnailData} onConfirmed={refreshThumbnail} />
            {/if}

            {#snippet empty()}
              <!-- Here, not in FilteredTimeline, so the person's name and photo stay above it. -->
              {#if filtered.activeFilterCount > 0}
                <FilteredEmptyState
                  message={$t('space_album_no_photos_match_filters')}
                  description={$t('filtered_empty_clear_hint')}
                  clearLabel={$t('timeline_empty_clear_filters')}
                  onClear={filtered.onClearAll}
                />
              {/if}
            {/snippet}
          </Timeline>
        {/key}
      </div>
    </FilteredTimeline>
  </div>
</main>

<header>
  {#if assetMultiSelectManager.selectionActive}
    <AssetSelectControlBar>
      {const Actions = $derived(getAssetBulkActions($t))}
      <CommandPaletteDefaultProvider name={$t('assets')} actions={Object.values(Actions)} />
      <ActionButton action={Actions.CreateSharedLink} />

      <SelectAllAction {timelineManager} assetInteraction={assetMultiSelectManager} />

      <ActionButton action={Actions.AddToAlbum} />
      <ActionButton action={Actions.Favorite} />
      <ActionButton action={Actions.Unfavorite} />
      <ButtonContextMenu icon={mdiDotsVertical} title={$t('menu')}>
        <DownloadAction menuItem filename={person.name || 'immich'} />
        <!-- The server moves faces on the user's own photos only. -->
        {#if assetMultiSelectManager.ownedAssets.length > 0}
          <MenuOption
            icon={mdiAccountMultipleCheckOutline}
            text={$t('fix_incorrect_match')}
            onClick={handleReassignAssets}
          />
        {/if}
        <RotateAction />
        <ActionMenuItem action={Actions.ChangeDate} />
        <ActionMenuItem action={Actions.ChangeDescription} />
        <ActionMenuItem action={Actions.ChangeLocation} />
        <ActionMenuItem action={Actions.Archive} />
        <ActionMenuItem action={Actions.Unarchive} />
        <ActionMenuItem action={Actions.Tag} />
        <SetVisibilityAction menuItem onVisibilitySet={handleSetVisibility} />
        <DeleteAssetsAction
          menuItem
          onAssetDelete={(assetIds) => handleDeleteAssets(assetIds)}
          onUndoDelete={(assets) => handleUndoDeleteAssets(assets)}
        />
      </ButtonContextMenu>
    </AssetSelectControlBar>
  {:else if viewMode === PersonPageViewMode.VIEW_ASSETS}
    <ControlAppBar backIcon={mdiArrowLeft} onClose={() => goto(previousRoute)}>
      {#snippet trailing()}
        <ContextMenuButton
          items={[
            SelectRepresentativeFace,
            ChooseFaceAutomatically,
            HidePerson,
            ShowPerson,
            SetDateOfBirth,
            Merge,
            SeparateFromGroupedPerson,
            ChangePersonType,
            Favorite,
            Unfavorite,
          ]}
          aria-label={$t('open')}
        />
      {/snippet}
    </ControlAppBar>
  {/if}
</header>

{#if viewMode === PersonPageViewMode.UNASSIGN_ASSETS}
  <UnmergeFaceSelector
    assetIds={assetMultiSelectManager.ownedAssets.map((a) => a.id)}
    personAssets={person}
    onClose={() => (viewMode = PersonPageViewMode.VIEW_ASSETS)}
    onConfirm={handleUnmerge}
  />
{/if}

{#if viewMode === PersonPageViewMode.MERGE_PEOPLE}
  <MergeFaceSelector {person} onBack={handleGoBack} onMerge={handleMerge} />
{/if}
