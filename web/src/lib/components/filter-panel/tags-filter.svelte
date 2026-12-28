<script lang="ts">
  import { Icon } from '@immich/ui';
  import { mdiMagnify } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import { SvelteMap, SvelteSet } from 'svelte/reactivity';
  import type { TagOption } from './filter-panel';
  import TagFilterRow from './tag-filter-row.svelte';
  import {
    buildTagTree,
    hasLevels,
    pathsAbove,
    tagLevelName,
    tagParentPath,
    visibleTagRows,
    type TagTreeNode,
  } from './tag-tree';

  interface Props {
    tags: TagOption[];
    selectedIds: string[];
    selectedNames?: Map<string, string>;
    onSelectionChange: (ids: string[]) => void;
  }

  let { tags, selectedIds, selectedNames, onSelectionChange }: Props = $props();

  let searchQuery = $state('');
  let extraPages = $state(0);

  const INITIAL_SHOW_COUNT = 10;
  const PAGE_SIZE = 50;

  // Cache tag names so orphaned tags can display their name even after removal from results
  const tagNameCache = new SvelteMap<string, string>();
  $effect(() => {
    for (const tag of tags) {
      tagNameCache.set(tag.id, tag.name);
    }
  });

  // Clear search when tags list changes (e.g. temporal filter refetch)
  let previousTagsLength = 0;
  $effect(() => {
    const currentLength = tags.length;
    if (previousTagsLength > 0 && currentLength !== previousTagsLength) {
      searchQuery = '';
      extraPages = 0;
    }
    previousTagsLength = currentLength;
  });

  // Orphaned tags: selected but not in current results
  let orphanedTags = $derived(
    selectedIds
      .filter((id) => tags.every((t) => t.id !== id))
      .map((id) => ({ id, name: selectedNames?.get(id) ?? tagNameCache.get(id) ?? id })),
  );

  /**
  Tags with levels show as a tree (#891, specs/2026-12-26-parent-tags-in-filters-design.md): top levels first, a
  chevron opens a level in place, a closed level says how many tags it holds. A library without levels keeps the flat
  list, unchanged. In the tree, typing searches each tag's own name at every level and shows its path under it; the
  flat list still matches whole paths.
  */
  let roots = $derived(buildTagTree(tags));
  let isTree = $derived(hasLevels(roots));
  let searching = $derived(searchQuery.trim() !== '');

  // A branch holding a selected tag opens by itself, until the reader closes it.
  const openedPaths = new SvelteSet<string>();
  const closedPaths = new SvelteSet<string>();
  let selectedBranches = $derived(pathsAbove(tags, selectedIds));
  const isOpen = (node: TagTreeNode) =>
    openedPaths.has(node.path) || (selectedBranches.has(node.path) && !closedPaths.has(node.path));
  function toggleBranch(node: TagTreeNode) {
    if (isOpen(node)) {
      openedPaths.delete(node.path);
      closedPaths.add(node.path);
    } else {
      closedPaths.delete(node.path);
      openedPaths.add(node.path);
    }
  }

  let filteredTags = $derived(
    searching
      ? tags.filter((t) =>
          (isTree ? tagLevelName(t.name) : t.name).toLowerCase().includes(searchQuery.trim().toLowerCase()),
        )
      : tags,
  );

  /**
  The list is always truncated — to INITIAL_SHOW_COUNT, or to a first page of search matches — and
  "Show more" adds one PAGE_SIZE at a time. Never render every match at once: each row mounts a
  tooltip and measures its own layout, and a one-letter search in a library with thousands of tags
  froze iOS Safari for ~15s doing exactly that (#1125).
  
  Truncation never hides a tag that is actually SELECTED. A library with thousands of tags will
  essentially never have the active one in the first ten, so a tag filter applied from anywhere
  other than this list (a contextual filter clicked in the asset viewer, a shared link, typed
  search) left the panel looking as though nothing was selected. Selected tags are hoisted rather
  than scrolled to: it needs no measurement, survives a re-fetch, and puts them alongside the
  orphaned tags already pinned above instead of splitting the selection across two places.
  */
  let visibleLimit = $derived((searchQuery.trim() ? PAGE_SIZE : INITIAL_SHOW_COUNT) + extraPages * PAGE_SIZE);

  let visibleTags = $derived.by(() => {
    if (filteredTags.length <= visibleLimit) {
      return filteredTags;
    }

    const selected = filteredTags.filter((tag) => selectedIds.includes(tag.id));
    if (selected.length === 0) {
      return filteredTags.slice(0, visibleLimit);
    }

    const rest = filteredTags.filter((tag) => !selectedIds.includes(tag.id));
    return [...selected, ...rest].slice(0, Math.max(visibleLimit, selected.length));
  });

  // The tree pages its open rows the same way. A selected tag beyond the page is pinned above the tree with its full
  // path: moving it to the head, as the flat list does, would take it out of its branch.
  let treeRows = $derived(isTree && !searching ? visibleTagRows(roots, isOpen) : []);
  let visibleTreeRows = $derived(
    treeRows.slice(0, visibleLimit).map((row) => ({
      ...row,
      branch: (row.first && row.node.children.length > 0 ? (isOpen(row.node) ? 'open' : 'closed') : 'none') as
        'open' | 'closed' | 'none',
    })),
  );
  let pinnedTags = $derived.by(() => {
    if (treeRows.length <= visibleLimit) {
      return [];
    }
    const shown = new Set(visibleTreeRows.map((row) => row.id));
    return tags.filter((tag) => selectedIds.includes(tag.id) && !shown.has(tag.id));
  });

  let remainingCount = $derived(
    Math.max(
      0,
      isTree && !searching ? treeRows.length - visibleTreeRows.length : filteredTags.length - visibleTags.length,
    ),
  );
  let nextPageCount = $derived(Math.min(PAGE_SIZE, remainingCount));

  function toggleTag(id: string) {
    const isSelected = selectedIds.includes(id);
    if (isSelected) {
      onSelectionChange(selectedIds.filter((tid) => tid !== id));
    } else {
      onSelectionChange([...selectedIds, id]);
    }
  }
</script>

<div data-testid="tags-filter">
  {#if tags.length === 0 && orphanedTags.length === 0}
    <p class="text-sm text-gray-400 dark:text-gray-500" data-testid="tags-empty">{$t('filter_no_tags_available')}</p>
  {:else}
    <!-- Search input -->
    <div class="relative mb-2">
      <div class="pointer-events-none absolute top-1/2 left-2 -translate-y-1/2 text-gray-400 dark:text-gray-500">
        <Icon icon={mdiMagnify} size="14" />
      </div>
      <input
        type="text"
        class="immich-form-input h-8 w-full rounded-lg pr-2 pl-7 text-sm"
        placeholder={$t('search_tags')}
        bind:value={searchQuery}
        oninput={() => {
          extraPages = 0;
        }}
        data-testid="tags-search-input"
      />
    </div>

    <!-- Orphaned tags (selected but no longer in suggestions) -->
    {#each orphanedTags as tag (tag.id)}
      <TagFilterRow id={tag.id} name={tag.name} checked dimmed onToggle={toggleTag} />
    {/each}

    <!-- Empty search results -->
    {#if filteredTags.length === 0 && searchQuery.trim()}
      <p class="text-sm text-gray-400 dark:text-gray-500" data-testid="tags-no-results">
        {$t('filter_no_matching_tags')}
      </p>
    {/if}

    {#if isTree && !searching}
      <!-- Selected tags the page leaves out, with their full path -->
      {#each pinnedTags as tag (tag.id)}
        <TagFilterRow id={tag.id} name={tag.name} checked onToggle={toggleTag} />
      {/each}

      <!-- Tag tree -->
      {#each visibleTreeRows as row (row.key)}
        <TagFilterRow
          id={row.id}
          name={row.node.name}
          checked={selectedIds.includes(row.id)}
          onToggle={toggleTag}
          chevron={row.branch}
          onChevron={() => toggleBranch(row.node)}
          depth={row.node.depth}
          inside={row.branch === 'closed' ? row.node.inside : undefined}
        />
      {/each}
    {:else}
      <!-- Tags list -->
      {#each visibleTags as tag (tag.id)}
        <TagFilterRow
          id={tag.id}
          name={isTree ? tagLevelName(tag.name) : tag.name}
          checked={selectedIds.includes(tag.id)}
          onToggle={toggleTag}
          detail={isTree ? tagParentPath(tag.name) || undefined : undefined}
        />
      {/each}
    {/if}

    <!-- Show more link -->
    {#if remainingCount > 0}
      <button
        type="button"
        class="py-1 text-xs font-medium text-immich-primary dark:text-immich-dark-primary"
        onclick={() => extraPages++}
        data-testid="tags-show-more"
      >
        {$t('filter_show_more', { values: { count: nextPageCount } })}
      </button>
    {/if}
  {/if}
</div>
