<script lang="ts">
  import { createFilterState } from '#lib/components/filter-panel/filter-panel.ts';
  import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
  import { Route } from '#lib/route.ts';
  import { getSearchablePageFilterState, getSearchablePageState } from '#lib/utils/searchable-page-search.ts';
  import { t } from 'svelte-i18n';
  import { page } from '$app/state';

  interface Props {
    spaceId: string;
    faceRecognitionEnabled?: boolean;
    photoCount?: number;
    albumCount?: number;
    memberCount?: number;
    isAdmin?: boolean;
    libraryCount?: number;
    familyCount?: number;
    canAddFamilyTree?: boolean;
  }

  let {
    spaceId,
    faceRecognitionEnabled = false,
    photoCount = 0,
    albumCount = 0,
    memberCount = 0,
    isAdmin = false,
    libraryCount = 0,
    familyCount = 0,
    canAddFamilyTree = false,
  }: Props = $props();

  const base = $derived(`/spaces/${spaceId}`);
  const path = $derived(page.url.pathname);

  interface Tab {
    key: string;
    label: string;
    href: string;
    badge?: number;
    external?: boolean;
    active: boolean;
  }

  // Photos owns the index + the optional `/photos[/assetId]` segment.
  const photosActive = $derived(path === base || path.startsWith(`${base}/photos`));

  // #767a: this tab used to be a hard-coded `/map?spaceId=<id>`, which silently dropped every
  // active filter and the search term on the way to the map. The Photos tab URL-backs both, so
  // rebuild the link from the live URL while that tab is the one being viewed.
  const mapHref = $derived(
    photosActive
      ? Route.map({
          spaceId,
          query: getSearchablePageState(new URL(page.url.href)).query,
          filters: { ...createFilterState(), ...getSearchablePageFilterState(new URL(page.url.href)) },
        })
      : Route.map({ spaceId }),
  );

  const tabs = $derived<Tab[]>(
    (
      [
        { key: 'photos', label: $t('photos'), href: base, badge: photoCount, active: photosActive },
        faceRecognitionEnabled
          ? {
              key: 'people',
              label: $t('people'),
              href: `${base}/people`,
              active: path.startsWith(`${base}/people`),
            }
          : undefined,
        {
          key: 'albums',
          label: $t('albums'),
          href: `${base}/albums`,
          badge: albumCount,
          active: path.startsWith(`${base}/albums`),
        },
        featureFlagsManager.value.familyTrees && (familyCount > 0 || canAddFamilyTree)
          ? {
              key: 'family',
              label: $t('family_trees'),
              href: `${base}/family`,
              badge: familyCount,
              active: path.startsWith(`${base}/family`),
            }
          : undefined,
        // External libraries are admin-only, so the tab is too.
        isAdmin
          ? {
              key: 'libraries',
              label: $t('spaces_libraries'),
              href: `${base}/libraries`,
              badge: libraryCount,
              active: path.startsWith(`${base}/libraries`),
            }
          : undefined,
        // #1046 — with the map feature off, /map redirects to /photos and would bounce the user out.
        featureFlagsManager.value.map
          ? {
              key: 'map',
              label: $t('map'),
              href: mapHref,
              external: true,
              active: false,
            }
          : undefined,
        {
          key: 'members',
          label: $t('members'),
          href: `${base}/members`,
          badge: memberCount,
          active: path.startsWith(`${base}/members`),
        },
        {
          key: 'activity',
          label: $t('spaces_activity'),
          href: `${base}/activity`,
          active: path.startsWith(`${base}/activity`),
        },
      ] as (Tab | undefined)[]
    ).filter((tab): tab is Tab => tab !== undefined),
  );
</script>

<nav
  class="flex gap-1 overflow-x-auto border-b border-gray-200 px-4 dark:border-gray-800"
  aria-label={$t('spaces')}
  data-testid="space-tabs"
>
  {#each tabs as tab (tab.key)}
    <a
      href={tab.href}
      data-testid="space-tab-{tab.key}"
      data-sveltekit-preload-data={tab.external ? 'off' : undefined}
      aria-current={tab.active ? 'page' : undefined}
      class="flex shrink-0 items-center gap-1.5 border-b-2 p-3 text-sm font-medium transition-colors
        {tab.active
        ? 'border-primary text-primary'
        : 'border-transparent text-gray-500 hover:text-gray-800 dark:text-gray-400 dark:hover:text-gray-100'}"
    >
      {tab.label}
      {#if tab.badge && tab.badge > 0}
        <span class="rounded-full bg-gray-200 px-1.5 py-0.5 text-xs text-gray-600 dark:bg-gray-700 dark:text-gray-300">
          {tab.badge}
        </span>
      {/if}
    </a>
  {/each}
</nav>
