<script lang="ts">
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import { CreateRoute } from '#lib/gallery/create/create-route.ts';
  import CreationItem from '#lib/gallery/creations/CreationItem.svelte';
  import { creationsQuery } from '#lib/gallery/creations/creation.query.ts';
  import { createQuery } from '#lib/queries/client.ts';
  import type { CreationResponseDto } from '@immich/sdk';
  import { Button, LoadingSpinner } from '@immich/ui';
  import { mdiTuneVariant } from '@mdi/js';
  import { tick, untrack } from 'svelte';
  import { t } from 'svelte-i18n';
  import { page } from '$app/state';

  type Props = {
    title: string;
  };

  let { title }: Props = $props();

  const creations = createQuery(creationsQuery);
  // A saved one stays with its link until the page is left, although the server no longer lists it.
  let shown = $state<CreationResponseDto[]>([]);
  let seen: string[] = [];

  $effect(() => {
    const added = (creations.data ?? []).filter(({ id }) => !seen.includes(id));
    if (added.length === 0) {
      return;
    }
    const isFirst = seen.length === 0;
    seen = [...seen, ...added.map(({ id }) => id)];
    untrack(() => (shown = [...shown, ...added]));
    // The browser looked for the one in the URL before there was any.
    if (isFirst && page.url.hash) {
      void tick().then(() => document.querySelector(`#${CSS.escape(page.url.hash.slice(1))}`)?.scrollIntoView());
    }
  });
</script>

<UserPageLayout {title}>
  {#snippet buttons()}
    <Button
      href={CreateRoute.creationRules()}
      shape="round"
      size="small"
      variant="ghost"
      color="secondary"
      leadingIcon={mdiTuneVariant}
    >
      {$t('creation_rules')}
    </Button>
  {/snippet}

  <div class="mx-auto max-w-6xl p-2 sm:p-4">
    {#if shown.length > 0}
      <p class="mb-6 text-sm text-gray-600 dark:text-gray-300">{$t('creations_hint')}</p>
      <div class="grid justify-items-center gap-x-8 gap-y-12 md:grid-cols-2 xl:grid-cols-3">
        {#each shown as creation (creation.id)}
          <CreationItem {creation} onDone={() => (shown = shown.filter(({ id }) => id !== creation.id))} />
        {/each}
      </div>
    {:else if creations.isPending}
      <div class="flex justify-center py-24"><LoadingSpinner /></div>
    {:else}
      <div class="flex flex-col items-center gap-4 py-24 text-center">
        <p class="max-w-md">{$t('creations_empty')}</p>
        <Button href={CreateRoute.creationRules()} shape="round" variant="outline">{$t('creation_rules')}</Button>
      </div>
    {/if}
  </div>
</UserPageLayout>
