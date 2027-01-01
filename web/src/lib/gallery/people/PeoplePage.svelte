<script lang="ts">
  import { scrollMemory } from '#lib/actions/scroll-memory.svelte.ts';
  import ActionMenuItem from '#lib/components/ActionMenuItem.svelte';
  import OnEvents from '#lib/components/OnEvents.svelte';
  import SearchPeople from '#lib/components/faces-page/PeopleSearch.svelte';
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import PeopleFaceStatisticsInfo from '#lib/components/people/people-face-statistics-info.svelte';
  import PeopleManagementGrid from '#lib/components/people/people-management-grid.svelte';
  import type { ManagedPerson } from '#lib/components/people/people-types.ts';
  import ButtonContextMenu from '#lib/components/shared-components/context-menu/ButtonContextMenu.svelte';
  import MenuOption from '#lib/components/shared-components/context-menu/MenuOption.svelte';
  import { PEOPLE_PAGE_SIZE, QueryParameter, SessionStorageKey } from '#lib/constants.ts';
  import Dropdown from '#lib/elements/Dropdown.svelte';
  import { unidentifiedPeoplePhotosHref } from '#lib/gallery/filter-panel/unidentified-people.ts';
  import PeopleCollectionModal from '#lib/gallery/people/PeopleCollectionModal.svelte';
  import PeopleCollections from '#lib/gallery/people/PeopleCollections.svelte';
  import { maxCollections } from '#lib/gallery/people/people-collections.ts';
  import { isSpaceEditor, updatePersonName } from '#lib/gallery/people/person.service.ts';
  import { searchPeopleWithSharedSpaces } from '#lib/gallery/people/space-person-name-merge.ts';
  import { getAllSpacesQuery } from '#lib/gallery/spaces/space.query.ts';
  import { PeopleFilterBy, PeopleSortBy, peopleViewSettings } from '#lib/gallery/stores/preferences.store.ts';
  import { clearQueryParam } from '#lib/gallery/utils/clear-query-param.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
  import PersonMergeSuggestionModal from '#lib/modals/PersonMergeSuggestionModal.svelte';
  import { queryClient } from '#lib/queries/client.ts';
  import { Route } from '#lib/route.ts';
  import { getPersonActions } from '#lib/services/person.service.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { websocketEvents } from '#lib/stores/websocket.ts';
  import { handlePromiseError } from '#lib/utils.ts';
  import { getGlobalPersonHref, getGlobalPersonThumbnailUrl } from '#lib/utils/global-person-route.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import {
    peopleFilterToTypeParam as filterToTypeParam,
    peopleSortToParam,
    resolvePeopleFilterBy,
  } from '#lib/utils/people-filter.ts';
  import { formatPeopleHeaderDescription } from '#lib/utils/people-statistics.ts';
  import { appendUniqueById, sortPeople } from '#lib/utils/people-utils.ts';
  import { normalizeSearchString } from '#lib/utils/string-utils.ts';
  import {
    getAllPeople,
    getPeopleFaceStatistics,
    getPerson,
    searchPerson,
    type PeopleResponseDto,
    type PeopleStatisticsResponseDto,
    type PersonResponseDto,
  } from '@immich/sdk';
  import { Icon, IconButton, modalManager, toastManager } from '@immich/ui';
  import {
    mdiAccountGroupOutline,
    mdiAccountMultipleCheckOutline,
    mdiAccountMultipleOutline,
    mdiAccountOff,
    mdiAccountQuestionOutline,
    mdiDotsVertical,
    mdiEyeOutline,
    mdiPaw,
    mdiPlus,
    mdiSortAlphabeticalAscending,
    mdiSortNumericDescending,
  } from '@mdi/js';
  import { createQuery } from '@tanstack/svelte-query';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';
  import { goto } from '$app/navigation';
  import { page } from '$app/state';

  interface Props {
    data: {
      people: PeopleResponseDto;
      peopleStatistics: PeopleStatisticsResponseDto | null;
      peopleListTotals: { total: number; hidden: number } | null;
    };
  }

  let { data }: Props = $props();

  let searchName = $state('');
  let newName = $state('');
  let currentPage = $state(1);
  let nextPage = $state(data.people.hasNextPage ? 2 : null);
  let personMerge1 = $state<PersonResponseDto>();
  let personMerge2 = $state<PersonResponseDto>();
  let potentialMergePeople: PersonResponseDto[] = $state([]);
  let editingPerson: PersonResponseDto | null = $state(null);
  let searchedPeopleLocal: PersonResponseDto[] = $state([]);
  let searchPeopleElement = $state<ReturnType<typeof SearchPeople>>();
  // The grid has two independent next-page triggers (the IntersectionObserver and the rAF sentinel
  // re-check), and both are gated on the `loading` prop below. Without it the same page is fetched
  // concurrently and appended twice.
  let loadingPage = $state(false);
  // Bumped whenever the list starts over from page 1 (a filter or order change). A page request
  // answers for the list it was asked for: one that comes back after the list started over is
  // dropped, or it would append rows of the old order and move the paging past the new page 2.
  let listGeneration = 0;
  // Tells the grid a new page 1 has landed, so it checks the sentinel again (see its `listKey`).
  let loadedListKey = $state(0);
  // Totals for the currently applied type filter. The overview-statistics endpoint is unfiltered, so
  // once a filter is active the header has to read the filtered list's own total instead, or it
  // reports the whole library above a filtered grid. `load` already applied the persisted filter, so
  // seed this from its response rather than leaving the header wrong until the first filter change.
  let listTotals = $state<{ total: number; hidden: number } | null>(data.peopleListTotals ?? null);

  onMount(() => {
    const getSearchedPeople = page.url.searchParams.get(QueryParameter.SEARCHED_PEOPLE);
    if (getSearchedPeople) {
      searchName = getSearchedPeople;
      if (searchPeopleElement) {
        handlePromiseError(searchPeopleElement.searchPeople(true, searchName));
      }
    }

    return websocketEvents.on('on_person_thumbnail', (personId: string) => {
      // `people` is a $derived, so its rows are not deeply reactive: replace the row instead of mutating it.
      people = people.map((person) =>
        person.id === personId ? { ...person, updatedAt: new Date().toISOString() } : person,
      );
    });
  });

  const loadInitialScroll = () =>
    new Promise<void>((resolve) => {
      // Load up to previously loaded page when returning.
      let newNextPage = sessionStorage.getItem(SessionStorageKey.INFINITE_SCROLL_PAGE);
      if (newNextPage && nextPage) {
        let startingPage = nextPage,
          pagesToLoad = Number.parseInt(newNextPage) - nextPage;

        if (pagesToLoad) {
          const generation = listGeneration;
          loadingPage = true;
          handlePromiseError(
            Promise.all(
              Array.from({ length: pagesToLoad }, (_, i) => {
                return getAllPeople({
                  withHidden: true,
                  withSharedSpaces: true,
                  page: startingPage + i,
                  size: PEOPLE_PAGE_SIZE,
                  // Restoring scroll must page over the SAME filtered list the first page came
                  // from; without this, returning to a filtered grid appends unfiltered people.
                  $type: filterToTypeParam(peopleFilterBy),
                  sortBy: peopleSortToParam(peopleSortBy),
                });
              }),
            )
              .then((pages) => {
                if (generation !== listGeneration) {
                  resolve();
                  return;
                }
                for (const page of pages) {
                  people = appendUniqueById(people, page.people);
                }
                currentPage = startingPage + pagesToLoad - 1;
                nextPage = pages.at(-1)?.hasNextPage ? startingPage + pagesToLoad : null;
                resolve(); // wait until extra pages are loaded
              })
              .finally(() => {
                if (generation === listGeneration) {
                  loadingPage = false;
                }
              }),
          );
        } else {
          resolve();
        }
        sessionStorage.removeItem(SessionStorageKey.INFINITE_SCROLL_PAGE);
      }
    });

  const loadNextPage = async () => {
    if (loadingPage || !nextPage) {
      return;
    }

    const generation = listGeneration;
    const requestedPage = nextPage;
    loadingPage = true;
    try {
      const { people: newPeople, hasNextPage } = await getAllPeople({
        withHidden: true,
        withSharedSpaces: true,
        page: requestedPage,
        size: PEOPLE_PAGE_SIZE,
        $type: filterToTypeParam(peopleFilterBy),
        sortBy: peopleSortToParam(peopleSortBy),
      });
      if (generation !== listGeneration) {
        return;
      }
      people = appendUniqueById(people, newPeople);
      currentPage = requestedPage;
      nextPage = hasNextPage ? requestedPage + 1 : null;
    } catch (error) {
      if (generation === listGeneration) {
        handleError(error, $t('errors.failed_to_load_people'));
      }
    } finally {
      if (generation === listGeneration) {
        loadingPage = false;
      }
    }
  };

  const handleSearch = async () => {
    const url = new URL(page.url.href);
    const getSearchedPeople = url.searchParams.get(QueryParameter.SEARCHED_PEOPLE);
    if (getSearchedPeople !== searchName) {
      url.searchParams.set(QueryParameter.SEARCHED_PEOPLE, searchName);
      await goto(url, { reset: false });
    }
  };

  const handleMerge = async ({ renameOnDecline = true }: { renameOnDecline?: boolean } = {}) => {
    if (!editingPerson || !personMerge1 || !personMerge2) {
      return;
    }

    const response = await modalManager.show(PersonMergeSuggestionModal, {
      personToMerge: personMerge1,
      personToBeMergedInto: personMerge2,
      potentialMergePeople,
    });

    if (!response) {
      if (renameOnDecline) {
        await updateName(personMerge1, newName);
      }
      return;
    }

    const [personToMerge, personToBeMergedInto] = response;

    const mergedPerson = await getPerson({ id: personToBeMergedInto.id });

    people = people.filter((person: PersonResponseDto) => person.id !== personToMerge.id);
    people = people.map((person: PersonResponseDto) => (person.id === personToBeMergedInto.id ? mergedPerson : person));

    if (personToBeMergedInto.name !== newName && editingPerson.id === personToBeMergedInto.id) {
      /*
       *
       * If the user merges one of the suggested people into the person he's editing, it's merging the suggested person AND renames
       * the person he's editing
       *
       */
      try {
        // Routed by profile: a space person's name lives on the space endpoint, not the owner-only one.
        await updatePersonName(personToBeMergedInto, newName);

        for (const person of people) {
          if (person.id === personToBeMergedInto.id) {
            person.name = newName;
            break;
          }
        }
        toastManager.primary($t('change_name_successfully'));
      } catch (error) {
        handleError(error, $t('errors.unable_to_save_name'));
      }
    }
  };

  const handleMergePeople = async (detail: PersonResponseDto) => {
    await goto(Route.viewPerson(detail, { previousRoute: Route.people(), action: 'merge' }));
  };

  const onResetSearchBar = async () => {
    await clearQueryParam(QueryParameter.SEARCHED_PEOPLE, new URL(page.url.href));
  };

  let people = $derived(data.people.people);

  let visiblePeople = $derived(people.filter((people) => !people.isHidden));
  let overviewStatistics = $derived(data.peopleStatistics);
  let peopleCountStatistics = $derived(listTotals ?? overviewStatistics ?? data.people);
  let hasUnsupportedStatsFilter = $derived(
    !!page.url.searchParams.get(QueryParameter.SEARCHED_PEOPLE) || !!searchName.trim(),
  );
  let countVisiblePeople = $derived(
    searchName ? searchedPeopleLocal.length : peopleCountStatistics.total - peopleCountStatistics.hidden,
  );
  let peopleStatisticsEnabled = $derived(featureFlagsManager.value.peopleStatistics);
  let headerDescription = $derived(
    formatPeopleHeaderDescription({
      visiblePeopleCount: countVisiblePeople,
      detectedFaceCount: overviewStatistics?.detectedFaceCount,
      locale: $locale,
      faceSingular: $t('face'),
      facePlural: $t('faces'),
      includeFaceCount: peopleStatisticsEnabled && !!overviewStatistics && !hasUnsupportedStatsFilter,
      showZeroPeople:
        hasUnsupportedStatsFilter || (peopleStatisticsEnabled && (overviewStatistics?.detectedFaceCount ?? 0) > 0),
    }),
  );
  let showFaceStatisticsInfo = $derived(
    peopleStatisticsEnabled && !!overviewStatistics && !hasUnsupportedStatsFilter && !!headerDescription,
  );
  let globalFaceStatisticsCacheKey = $derived(`user:${authManager.user.id}:global:people:withSharedSpaces=true`);
  const loadGlobalFaceStatistics = () => getPeopleFaceStatistics({ withSharedSpaces: true });
  const peopleSortOptions = [PeopleSortBy.PhotoCount, PeopleSortBy.Name];
  const peopleSortIcons: Record<PeopleSortBy, string> = {
    [PeopleSortBy.PhotoCount]: mdiSortNumericDescending,
    [PeopleSortBy.Name]: mdiSortAlphabeticalAscending,
  };
  let peopleSortByNames: Record<PeopleSortBy, string> = $derived({
    [PeopleSortBy.PhotoCount]: $t('sort_people_most_photos'),
    [PeopleSortBy.Name]: $t('name'),
  });
  let peopleSortBy = $derived(
    Object.values(PeopleSortBy).includes($peopleViewSettings.sortBy)
      ? $peopleViewSettings.sortBy
      : PeopleSortBy.PhotoCount,
  );
  let showPeople = $derived(sortPeople(searchName ? searchedPeopleLocal : visiblePeople, peopleSortBy));

  // People-page type filter. Server-side rather than a filter over `people`: the grid is paged
  // (PEOPLE_PAGE_SIZE at a time) and pets are a small fraction of a real library, so filtering only
  // what has been loaded would show a near-empty grid until you scrolled to the very end.
  const peopleFilterOptions = [PeopleFilterBy.All, PeopleFilterBy.People, PeopleFilterBy.Pets];
  const peopleFilterIcons: Record<PeopleFilterBy, string> = {
    [PeopleFilterBy.All]: mdiAccountGroupOutline,
    [PeopleFilterBy.People]: mdiAccountMultipleOutline,
    [PeopleFilterBy.Pets]: mdiPaw,
  };
  let peopleFilterNames: Record<PeopleFilterBy, string> = $derived({
    [PeopleFilterBy.All]: $t('all'),
    [PeopleFilterBy.People]: $t('people'),
    [PeopleFilterBy.Pets]: $t('pets'),
  });
  let peopleFilterBy = $derived(resolvePeopleFilterBy($peopleViewSettings.filterBy));
  // "No people" under an empty Pets filter reads as a claim about the whole library, which is
  // exactly backwards: the library still has people, it just has no pets.
  let emptyStateMessageKey: 'search_no_people' | 'search_no_people_named' | 'search_no_pets' = $derived(
    searchName
      ? 'search_no_people_named'
      : peopleFilterBy === PeopleFilterBy.Pets
        ? 'search_no_pets'
        : 'search_no_people',
  );
  // A type filter that matches nothing — Pets after a pet-detection reset, say — legitimately
  // empties `people` without meaning the library has none. Gating the toolbar on the loaded rows
  // alone takes the filter dropdown down with them, stranding the user on the empty view with no
  // control to get back to All.
  let hasPeopleControls = $derived(people.length > 0 || peopleFilterBy !== PeopleFilterBy.All);
  const collections = $derived(authManager.preferences.people.collections);
  const showGroups = $derived(!searchName && peopleFilterBy !== PeopleFilterBy.Pets);

  // The filter and the order are both applied by the server before it pages (#1417), so changing
  // either starts the list over from page 1.
  const reloadFirstPage = async () => {
    const generation = ++listGeneration;
    loadingPage = true;
    try {
      const result = await getAllPeople({
        withHidden: true,
        withSharedSpaces: true,
        page: 1,
        size: PEOPLE_PAGE_SIZE,
        $type: filterToTypeParam(peopleFilterBy),
        sortBy: peopleSortToParam(peopleSortBy),
      });
      // Two quick changes: only the last one's answer stands.
      if (generation !== listGeneration) {
        return;
      }
      people = result.people;
      loadedListKey = generation;
      listTotals = { total: result.total, hidden: result.hidden };
      currentPage = 1;
      nextPage = result.hasNextPage ? 2 : null;
    } catch (error) {
      if (generation === listGeneration) {
        handleError(error, $t('errors.failed_to_load_people'));
      }
    } finally {
      if (generation === listGeneration) {
        loadingPage = false;
      }
    }
  };

  const handleFilterChange = async (filterBy: PeopleFilterBy) => {
    $peopleViewSettings.filterBy = filterBy;
    await reloadFirstPage();
  };

  const handleSortChange = async (sortBy: PeopleSortBy) => {
    $peopleViewSettings.sortBy = sortBy;
    await reloadFirstPage();
  };

  const getPersonHref = (person: PersonResponseDto) => getGlobalPersonHref(person, Route.people());

  const getPersonThumbnail = (person: PersonResponseDto) => getGlobalPersonThumbnailUrl(person);

  const isPersonalPrimary = (person: PersonResponseDto) =>
    !person.primaryProfile || person.primaryProfile.type === 'user-person';
  const isSpacePrimary = (person: PersonResponseDto) =>
    person.primaryProfile?.type === 'space-person' && !!person.primaryProfile.spaceId;

  // Space-person renames need the owner/editor role, read from the spaces list; rows stay editable
  // until it says otherwise (the server enforces the role regardless).
  const spacesQuery = createQuery(
    () => ({ ...getAllSpacesQuery(), enabled: people.some((person) => isSpacePrimary(person)) }),
    () => queryClient,
  );
  const canEditSpacePerson = (person: PersonResponseDto) => {
    const spaceId = person.primaryProfile?.type === 'space-person' ? person.primaryProfile.spaceId : undefined;
    return !spaceId || isSpaceEditor(spacesQuery.data, spaceId, authManager.user.id);
  };
  const canEditName = (person: PersonResponseDto) =>
    isPersonalPrimary(person) || (isSpacePrimary(person) && canEditSpacePerson(person));

  const toManagedPerson = (person: PersonResponseDto): ManagedPerson => ({
    id: person.id,
    displayName: person.name ?? '',
    canonicalName: person.name ?? '',
    thumbnailUrl: getPersonThumbnail(person),
    href: getPersonHref(person),
    isHidden: person.isHidden,
    isFavorite: person.isFavorite,
    type: person.type,
    species: person.species,
    assetCount: person.numberOfAssets,
    canEditPersonalProfile: isPersonalPrimary(person),
  });

  const onNameChangeSubmit = async (name: string, targetPerson: PersonResponseDto) => {
    editingPerson = targetPerson;
    newName = name;
    try {
      if (name === targetPerson.name) {
        return;
      }

      if (name === '') {
        await updateName(targetPerson, '');
        return;
      }

      const personWithSimilarName = await findPeopleWithSimilarName(name, targetPerson.id);
      if (personWithSimilarName) {
        personMerge1 = targetPerson;
        personMerge2 = personWithSimilarName;
        potentialMergePeople = people
          .filter(
            (person: PersonResponseDto) =>
              normalizeSearchString(personMerge2?.name ?? '') === normalizeSearchString(person.name) &&
              person.id !== personMerge2?.id &&
              person.id !== personMerge1?.id &&
              !person.isHidden,
          )
          .slice(0, 3);
        await handleMerge();
        return;
      }
      await updateName(targetPerson, name);
    } catch (error) {
      handleError(error, $t('errors.unable_to_save_name'));
    }
  };

  const updateName = async (targetPerson: PersonResponseDto, name: string) => {
    const updatedPerson = await updatePersonName(targetPerson, name);
    people = people.map((person: PersonResponseDto) => (person.id === targetPerson.id ? updatedPerson : person));
    newName = '';
  };

  // Picking a suggestion is an explicit "same person" choice, so declining the merge leaves the name alone
  // rather than renaming to the suggestion's name the way a typed exact match does.
  const onSuggestionSelect = async (suggestion: PersonResponseDto, targetPerson: PersonResponseDto) => {
    editingPerson = targetPerson;
    newName = suggestion.name ?? '';
    personMerge1 = targetPerson;
    personMerge2 = suggestion;
    potentialMergePeople = [];
    try {
      await handleMerge({ renameOnDecline: false });
    } catch (error) {
      handleError(error, $t('errors.unable_to_save_name'));
    }
  };

  const findPeopleWithSimilarName = async (name: string, personId: string) => {
    // Shared-space people too: an editor naming a space person owns none of the existing ones (#1100).
    const searchResult = await searchPerson({ name, withHidden: true, withSharedSpaces: true });
    const normalizedName = normalizeSearchString(name);
    return searchResult.find(
      (person) => normalizeSearchString(person.name) === normalizedName && person.id !== personId && person.name,
    );
  };

  const onPersonUpdate = (response: PersonResponseDto) => {
    people = people.map((person: PersonResponseDto) => {
      if (person.id === response.id) {
        return response;
      }
      return person;
    });
  };
</script>

<OnEvents {onPersonUpdate} />

<UserPageLayout
  title={$t('people')}
  description={headerDescription}
  {@attach scrollMemory({
    routeStartsWith: Route.people(),
    beforeSave: () => {
      if (currentPage) {
        sessionStorage.setItem(SessionStorageKey.INFINITE_SCROLL_PAGE, currentPage.toString());
      }
    },
    beforeClear: () => {
      sessionStorage.removeItem(SessionStorageKey.INFINITE_SCROLL_PAGE);
    },
    beforeScroll: loadInitialScroll,
  })}
>
  {#snippet descriptionTrailing()}
    {#if showFaceStatisticsInfo}
      <PeopleFaceStatisticsInfo cacheKey={globalFaceStatisticsCacheKey} loadStatistics={loadGlobalFaceStatistics} />
    {/if}
  {/snippet}

  {#snippet buttons()}
    {#if hasPeopleControls}
      <div class="flex items-center justify-center gap-0.5 sm:gap-2">
        <div class="hidden sm:block">
          <div class="h-10 w-40 xl:w-80">
            <SearchPeople
              bind:this={searchPeopleElement}
              type="searchBar"
              placeholder={$t('search_people')}
              onReset={onResetSearchBar}
              onSearch={handleSearch}
              withSharedSpaces={true}
              bind:searchName
              bind:searchedPeopleLocal
            />
          </div>
        </div>
        <Dropdown
          title={$t('filter_people_by')}
          options={peopleFilterOptions}
          selectedOption={peopleFilterBy}
          onSelect={(filterBy) => handlePromiseError(handleFilterChange(filterBy))}
          render={(filterBy) => ({ title: peopleFilterNames[filterBy], icon: peopleFilterIcons[filterBy] })}
        />
        <Dropdown
          title={$t('sort_people_by')}
          options={peopleSortOptions}
          selectedOption={peopleSortBy}
          onSelect={(sortBy) => handlePromiseError(handleSortChange(sortBy))}
          render={(sortBy) => ({ title: peopleSortByNames[sortBy], icon: peopleSortIcons[sortBy] })}
        />
        {#if showGroups && collections && collections.length < maxCollections}
          <IconButton
            icon={mdiPlus}
            shape="round"
            variant="ghost"
            aria-label={$t('people_collection_create')}
            title={$t('people_collection_create')}
            onclick={() => modalManager.show(PeopleCollectionModal, {})}
          />
        {/if}
        <ButtonContextMenu icon={mdiDotsVertical} title={$t('menu')} align="top-right" direction="left" size="medium">
          <MenuOption
            href={unidentifiedPeoplePhotosHref()}
            icon={mdiAccountQuestionOutline}
            text={$t('filter_unidentified_people')}
          />
          <MenuOption href="/people/manage" icon={mdiEyeOutline} text={$t('show_and_hide_people')} />
        </ButtonContextMenu>
      </div>
    {/if}
  {/snippet}

  {#if showGroups && collections?.length}
    <PeopleCollections people={visiblePeople} {collections} />
    {#if countVisiblePeople > 0}
      <h2 class="mx-2.5 mt-5 mb-1 text-xl font-semibold">{$t('people')}</h2>
    {/if}
  {/if}

  {#if countVisiblePeople > 0 && (!searchName || searchedPeopleLocal.length > 0)}
    <PeopleManagementGrid
      people={showPeople}
      {toManagedPerson}
      hasNextPage={!!nextPage && !searchName}
      loading={loadingPage}
      loadedPages={currentPage}
      listKey={loadedListKey}
      {loadNextPage}
      canEditNames={canEditName}
      canShowActions
      onNameSubmit={onNameChangeSubmit}
      searchNameSuggestions={searchPeopleWithSharedSpaces}
      {onSuggestionSelect}
    >
      {#snippet actions(person)}
        {const Actions = $derived(getPersonActions($t, person))}
        <ButtonContextMenu
          buttonClass="icon-white-drop-shadow"
          color="secondary"
          size="medium"
          variant="filled"
          icon={mdiDotsVertical}
          title={$t('show_person_options')}
        >
          {#if isPersonalPrimary(person)}
            <ActionMenuItem action={Actions.HidePerson} />
            <ActionMenuItem action={Actions.SetDateOfBirth} />
            <MenuOption
              onClick={() => handleMergePeople(person)}
              icon={mdiAccountMultipleCheckOutline}
              text={$t('merge_people')}
            />
          {/if}
          <ActionMenuItem action={Actions.Favorite} />
          <ActionMenuItem action={Actions.Unfavorite} />
        </ButtonContextMenu>
      {/snippet}
    </PeopleManagementGrid>
  {:else}
    <div class="flex min-h-[calc(66vh-11rem)] w-full place-content-center items-center dark:text-white">
      <div class="flex flex-col content-center items-center text-center">
        <Icon icon={mdiAccountOff} size="3.5em" />
        <p class="mt-5 line-clamp-2 max-w-lg overflow-hidden text-3xl font-medium">
          {$t(emptyStateMessageKey, { values: { name: searchName } })}
        </p>
      </div>
    </div>
  {/if}
</UserPageLayout>
