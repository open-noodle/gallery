<script lang="ts">
  import { initInput } from '#lib/actions/focus.ts';
  import { maximumLengthSearchPeople, timeBeforeShowLoadingSpinner } from '#lib/constants.ts';
  import SearchBar from '#lib/elements/SearchBar.svelte';
  import { LatestPeopleSearch, isPeopleSearchComplete } from '#lib/gallery/people/people-search-request.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { searchNameLocal } from '#lib/utils/person.ts';
  import { searchPerson, type PersonResponseDto } from '@immich/sdk';
  import { t } from 'svelte-i18n';

  let searchedPeople: PersonResponseDto[] = [];
  let searchWord: string;
  const requests = new LatestPeopleSearch();

  const search = () => {
    searchedPeopleLocal = searchNameLocal(searchName, searchedPeople, numberPeopleToSearch);
  };

  const reset = () => {
    searchedPeopleLocal = [];
    cancelPreviousRequest();
    onReset();
  };

  const cancelPreviousRequest = () => {
    requests.cancel();
    showLoadingSpinner = false;
  };

  interface Props {
    searchName: string;
    searchedPeopleLocal: PersonResponseDto[];
    type: 'searchBar' | 'input';
    numberPeopleToSearch?: number;
    inputClass?: string;
    showLoadingSpinner?: boolean;
    placeholder?: string;
    withSharedSpaces?: boolean;
    onReset?: () => void;
    onSearch?: () => void;
  }

  let {
    searchName = $bindable(),
    // eslint-disable-next-line no-useless-assignment
    searchedPeopleLocal = $bindable(),
    type,
    numberPeopleToSearch = maximumLengthSearchPeople,
    inputClass = 'w-full gap-2',
    showLoadingSpinner = $bindable(false),
    placeholder = $t('name_or_nickname'),
    withSharedSpaces = false,
    onReset = () => {},
    onSearch = () => {},
  }: Props = $props();

  const handleReset = () => {
    reset();
    onReset();
  };

  export async function searchPeople(force?: boolean, name?: string) {
    searchName = name ?? searchName;
    onSearch();
    if (searchName === '') {
      reset();
      return;
    }
    if (
      !force &&
      searchedPeople.length > 0 &&
      isPeopleSearchComplete(searchedPeople.length, withSharedSpaces) &&
      searchName.startsWith(searchWord)
    ) {
      search();
      return;
    }
    const query = searchName;
    const timeout = setTimeout(() => (showLoadingSpinner = true), timeBeforeShowLoadingSpinner);
    let isLatest = true;
    try {
      const result = await requests.run(
        (signal) => searchPerson({ name: query, ...(withSharedSpaces && { withSharedSpaces }) }, { signal }),
        { immediate: force },
      );
      isLatest = result !== undefined;
      if (result) {
        searchedPeople = result.value;
        searchWord = query;
      }
    } catch (error) {
      handleError(error, $t('errors.cant_search_people'));
    } finally {
      clearTimeout(timeout);
      if (isLatest) {
        showLoadingSpinner = false;
        search();
      }
    }
  }
</script>

{#if type === 'searchBar'}
  <SearchBar
    bind:name={searchName}
    {showLoadingSpinner}
    {placeholder}
    onReset={handleReset}
    onSearch={({ force }) => searchPeople(force ?? false)}
  />
{:else}
  <input
    class={inputClass}
    type="text"
    {placeholder}
    bind:value={searchName}
    oninput={() => searchPeople(false)}
    use:initInput
  />
{/if}
