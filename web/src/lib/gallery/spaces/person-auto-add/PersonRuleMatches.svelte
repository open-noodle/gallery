<script lang="ts">
  import { decideMutation, getMatchesQuery, type RuleScope } from '#lib/gallery/spaces/person-auto-add/rule.query.ts';
  import { queryClient } from '#lib/queries/client.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import {
    AssetMediaSize,
    SpacePersonAction,
    SpacePersonResult,
    SpacePersonSource,
    type SpacePersonDecisionDto,
  } from '@immich/sdk';
  import { Button, Icon, LoadingSpinner } from '@immich/ui';
  import { mdiCheck } from '@mdi/js';
  import { createInfiniteQuery, createMutation } from '@tanstack/svelte-query';
  import { t } from 'svelte-i18n';
  import { SvelteSet } from 'svelte/reactivity';

  interface Props {
    scope: RuleScope;
    revision: string;
    pendingCount: number;
    hiddenFromMyTimeline: boolean;
  }

  let { scope, revision, pendingCount, hiddenFromMyTimeline }: Props = $props();

  type Source = SpacePersonDecisionDto['source'];
  let source = $state<Source>(SpacePersonSource.Pending);
  const selected = new SvelteSet<string>();
  const matches = createInfiniteQuery(
    () => getMatchesQuery(scope, revision, source),
    () => queryClient,
  );
  const decide = createMutation(
    () => decideMutation(scope, hiddenFromMyTimeline),
    () => queryClient,
  );
  const stale = $derived(matches.data?.pages.some((page) => page.revision !== revision));
  const items = $derived(matches.data?.pages.flatMap((page) => page.items) ?? []);
  const chosen = $derived(items.filter(({ faceUpdateId }) => selected.has(faceUpdateId)));
  const failures = $derived(
    decide.data?.items.filter(
      ({ result }) => result !== SpacePersonResult.Published && result !== SpacePersonResult.Rejected,
    ) ?? [],
  );

  const changeSource = (value: Source) => {
    selected.clear();
    decide.reset();
    source = value;
  };

  const submit = (action: SpacePersonDecisionDto['action']) => {
    if (chosen.length === 0 || stale || decide.isPending) {
      return;
    }
    decide.mutate(
      [
        {
          spaceId: scope.spaceId,
          spacePersonDecisionDto: { expectedRevision: revision, source, action, items: chosen },
        },
      ],
      {
        onSettled: () => selected.clear(),
      },
    );
  };
</script>

<div class="flex flex-wrap gap-2 border-t border-current/10 pt-4">
  <Button
    size="small"
    variant={source === SpacePersonSource.Pending ? 'filled' : 'ghost'}
    aria-pressed={source === SpacePersonSource.Pending}
    onclick={() => changeSource(SpacePersonSource.Pending)}
    disabled={decide.isPending}
  >
    {$t('space_auto_add_pending')} ({pendingCount})
  </Button>
  <Button
    size="small"
    variant={source === SpacePersonSource.Preview ? 'filled' : 'ghost'}
    aria-pressed={source === SpacePersonSource.Preview}
    onclick={() => changeSource(SpacePersonSource.Preview)}
    disabled={decide.isPending}
  >
    {$t('space_auto_add_preview')}
  </Button>
</div>

{#if failures.length > 0}
  <p role="alert" class="rounded-xl bg-subtle p-3 text-sm">
    {$t('space_auto_add_partial', { values: { count: failures.length } })}
  </p>
{:else if decide.isSuccess}
  <p role="status" class="text-sm">
    {$t(
      decide.variables[0].spacePersonDecisionDto.action === SpacePersonAction.Approve
        ? 'spaces_added_photos'
        : 'space_auto_add_declined',
      { values: { count: decide.data.items.length } },
    )}
  </p>
{/if}

{#if matches.isError || stale}
  <p role="alert">{$t('space_auto_add_stale')}</p>
{:else if matches.isPending}
  <LoadingSpinner />
{:else if items.length === 0}
  <p class="text-center text-sm">{$t('timeline_empty_filtered_title')}</p>
{:else}
  <div class="grid max-h-[45dvh] grid-cols-2 gap-2 overflow-y-auto p-1 sm:grid-cols-3">
    {#each items as item, index (item.assetId)}
      {const checked = $derived(selected.has(item.faceUpdateId))}
      <button
        type="button"
        class="relative aspect-square rounded-lg bg-subtle aria-pressed:ring-2 aria-pressed:ring-primary"
        aria-label="{$t('image')} {index + 1}"
        aria-pressed={checked}
        disabled={decide.isPending || (!checked && chosen.length >= 100)}
        onclick={() => (checked ? selected.delete(item.faceUpdateId) : selected.add(item.faceUpdateId))}
      >
        <img
          src={getAssetMediaUrl({ id: item.assetId, size: AssetMediaSize.Thumbnail })}
          alt=""
          class="size-full rounded-lg object-contain"
          loading="lazy"
        />
        <span
          class="absolute inset-s-2 top-2 grid size-6 place-items-center rounded-full border-2 border-white text-white {checked
            ? 'bg-primary'
            : 'bg-black/30'}"
        >
          {#if checked}<Icon icon={mdiCheck} size="16" />{/if}
        </span>
      </button>
    {/each}
    {#if matches.hasNextPage}
      <div class="col-span-full text-center">
        <Button
          size="small"
          variant="ghost"
          disabled={matches.isFetching || decide.isPending}
          onclick={() => matches.fetchNextPage()}
        >
          {$t('load_more')}
        </Button>
      </div>
    {/if}
  </div>
  <div class="flex flex-wrap items-center justify-end gap-2">
    <span class="me-auto text-sm">{$t('selected_count', { values: { count: chosen.length } })}</span>
    <Button
      color="secondary"
      disabled={chosen.length === 0 || decide.isPending}
      onclick={() => submit(SpacePersonAction.Reject)}
    >
      {$t('decline')}
    </Button>
    <Button disabled={chosen.length === 0 || decide.isPending} onclick={() => submit(SpacePersonAction.Approve)}>
      {$t('add_to_space')}
    </Button>
  </div>
{/if}
