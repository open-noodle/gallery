<script lang="ts">
  import type { FamilyTreeSummaryResponseDto } from '@immich/sdk';
  import { Icon } from '@immich/ui';
  import { mdiAccountGroupOutline, mdiFamilyTree, mdiLockOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';
  import FamilyPortrait from './FamilyPortrait.svelte';
  import { toFamilyGraph } from './graph.ts';
  import { layoutFamily } from './layout.ts';
  import { getMemberPictureUrl } from './urls.ts';

  type Props = { tree: FamilyTreeSummaryResponseDto; href: string };
  let { tree, href }: Props = $props();

  const WIDTH = 320;
  const HEIGHT = 190;
  let cardWidth = $state(WIDTH);

  const graph = $derived(
    tree.members && tree.partnerships && tree.parents
      ? toFamilyGraph({
          members: tree.members,
          partnerships: tree.partnerships,
          parents: tree.parents,
          openingMemberId: tree.openingMemberId ?? null,
        })
      : undefined,
  );
  const layout = $derived(graph && graph.members.size > 0 ? layoutFamily(graph) : undefined);
  const box = $derived.by(() => {
    if (!layout) {
      return;
    }
    const points = [...layout.positions.values()];
    const left = Math.min(...points.map(({ x }) => x)) - 80;
    const right = Math.max(...points.map(({ x }) => x)) + 80;
    const top = Math.min(...points.map(({ y }) => y)) - 80;
    const bottom = Math.max(...points.map(({ y }) => y)) + 80;
    const scale = Math.min(WIDTH / (right - left), HEIGHT / (bottom - top), 0.5);
    return {
      scale,
      x: (WIDTH - (right - left) * scale) / 2 - left * scale,
      y: (HEIGHT - (bottom - top) * scale) / 2 - top * scale,
    };
  });
  const isPrivate = $derived(tree.role === 'owner' && tree.spaces.length === 0 && !tree.users?.length);
  const audience = $derived.by(() => {
    const [first, ...rest] = tree.spaces;
    if (first) {
      return rest.length > 0
        ? $t('family_shared_in_spaces', { values: { name: first.name, count: rest.length } })
        : first.name;
    }
    if (tree.users?.length) {
      return $t('family_shared_with_people', { values: { count: tree.users.length } });
    }
    return isPrivate ? $t('family_only_you') : $t('family_shared_with_you');
  });
</script>

<a
  {href}
  class="group rounded-2xl border border-transparent p-4 hover:border-gray-200 hover:bg-gray-100 dark:hover:border-gray-800 dark:hover:bg-gray-900"
  data-testid="family-tree-card"
>
  <div
    bind:clientWidth={cardWidth}
    class="relative overflow-hidden rounded-2xl bg-gray-100 dark:bg-gray-900"
    style="aspect-ratio:{WIDTH}/{HEIGHT}"
    aria-hidden="true"
  >
    {#if layout && box && graph}
      <div
        class="absolute inset-s-1/2 top-1/2"
        style="width:{WIDTH}px;height:{HEIGHT}px;transform:translate(-50%,-50%) scale({cardWidth / WIDTH})"
      >
        <div
          class="absolute inset-s-0 top-0 origin-top-left"
          style="transform:translate({box.x}px,{box.y}px) scale({box.scale})"
        >
          <svg class="lines absolute overflow-visible" width="1" height="1" style="stroke-width:{1.4 / box.scale}">
            {#each layout.lines as line (line.key)}<path d={line.d} />{/each}
          </svg>
          {#each [...layout.positions] as [id, point] (id)}
            {const member = $derived(graph.members.get(id)!)}
            <span class="absolute -translate-1/2" style="left:{point.x}px;top:{point.y}px">
              <FamilyPortrait
                name={member.name}
                url={getMemberPictureUrl(tree.id, member)}
                isPlaceholder={member.isPlaceholder}
                isDeceased={member.isDeceased || !!member.died}
                class="size-24 text-2xl"
              />
            </span>
          {/each}
        </div>
      </div>
    {:else}
      <span class="absolute inset-0 flex items-center justify-center text-gray-400">
        <Icon icon={mdiFamilyTree} size="2.4rem" aria-hidden />
      </span>
    {/if}
  </div>
  <p class="mt-4 truncate text-lg/6 font-semibold group-hover:text-primary">{tree.name}</p>
  <p class="text-sm text-gray-500 dark:text-gray-400">
    {tree.since
      ? $t('family_people_since', { values: { count: tree.peopleCount, year: String(Number(tree.since)) } })
      : $t('family_people_count', { values: { count: tree.peopleCount } })}
  </p>
  <p class="mt-1 flex items-center gap-1.5 text-sm text-gray-500 dark:text-gray-400">
    <Icon icon={isPrivate ? mdiLockOutline : mdiAccountGroupOutline} size="1rem" aria-hidden />
    <span class="truncate">{audience}</span>
  </p>
</a>

<style>
  .lines {
    fill: none;
    stroke: color-mix(in srgb, var(--immich-ui-muted) 45%, transparent);
  }
</style>
