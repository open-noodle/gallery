<script lang="ts">
  import { changeLines, fieldLabelList, roleLabel } from '#lib/gallery/super-administration/activity-format.ts';
  import {
    SuperAdministrationError,
    listActivity,
    listChanges,
    type SuperAdministrationActivity,
  } from '#lib/gallery/super-administration/super-administration.query.ts';
  import { Route } from '#lib/route.ts';
  import { Button } from '@immich/ui';
  import { DateTime } from 'luxon';
  import { onMount } from 'svelte';
  import { locale, t, type Translations } from 'svelte-i18n';

  // The super-administration audit log, newest first. `all` is every change a super-administrator made to someone
  // else's photos, albums or Spaces and every role change, readable by role holders only. `owner` is what was changed
  // on the signed-in account's own items, readable by that account.
  const { scope = 'all' }: { scope?: 'all' | 'owner' } = $props();
  const pageSize = 50;

  let entries = $state<SuperAdministrationActivity[]>([]);
  let loading = $state(true);
  let failed = $state(false);
  let exhausted = $state(false);

  const load = async (before?: string) => {
    loading = true;
    failed = false;
    try {
      const page = await (scope === 'owner' ? listChanges : listActivity)({ before });
      entries = before ? [...entries, ...page] : page;
      exhausted = page.length < pageSize;
    } catch (error) {
      // An older server has no list of an owner's changes: nothing to show, not an error.
      if (scope === 'owner' && error instanceof SuperAdministrationError && error.status === 404) {
        exhausted = true;
      } else {
        failed = true;
      }
    } finally {
      loading = false;
    }
  };

  onMount(() => void load());

  // 'albumAsset.create' -> 'album_asset_create'
  const operationKey = (operation: string) =>
    `super_administration.activity.${operation
      .replaceAll(/([a-z])([A-Z])/g, '$1_$2')
      .replaceAll('.', '_')
      .toLowerCase()}`;

  const action = (operation: string) => {
    const key = operationKey(operation);
    const text = $t(key as Translations);
    return text === key ? operation : text;
  };

  const translate = (key: Translations, options?: { values?: Record<string, string | number> }) => $t(key, options);

  const href = (entry: SuperAdministrationActivity) => {
    if (!entry.targetId) {
      return;
    }
    switch (entry.targetType) {
      case 'asset': {
        return Route.viewAsset({ id: entry.targetId });
      }
      case 'album': {
        return Route.viewAlbum({ id: entry.targetId });
      }
      case 'space': {
        return Route.viewSpace({ id: entry.targetId });
      }
      case 'stack':
      case null: {
        return;
      }
    }
  };

  const relative = (iso: string) =>
    DateTime.fromISO(iso)
      .setLocale($locale ?? 'en')
      .toRelative() ?? iso;
  const absolute = (iso: string) =>
    DateTime.fromISO(iso)
      .setLocale($locale ?? 'en')
      .toLocaleString(DateTime.DATETIME_MED);

  const removed = $derived($t('super_administration.removed_account'));
</script>

{#snippet body()}
  {#if entries.length === 0 && !loading && !failed}
    <p class="mt-4 text-sm text-muted">
      {$t(scope === 'owner' ? 'super_administration.changes_empty' : 'super_administration.activity_empty')}
    </p>
  {/if}

  <ol class="mt-4 grid gap-3" data-testid="super-administration-activity">
    {#each entries as entry (entry.id)}
      {const link = href(entry)}
      {const target = entry.targetName ?? entry.details?.name}
      {const lines = changeLines(translate, $locale ?? 'en', entry.details?.changes)}
      <li class="grid gap-0.5 text-sm">
        <p>
          <span class="font-medium">{entry.actorName ?? removed}</span>
          {action(entry.operation)}
          {#if target}
            ·
            {#if link}
              <a class="font-medium text-primary hover:underline" href={link}>{target}</a>
            {:else}
              <span class="font-medium">{target}</span>
            {/if}
          {:else if entry.targetId}
            · <span class="text-muted">{$t('super_administration.activity_target_removed')}</span>
          {/if}
        </p>
        <p class="text-xs text-muted">
          {#if scope === 'all' && entry.ownerId && entry.ownerId !== entry.actorId}
            {$t(
              entry.operation.startsWith('role.')
                ? 'super_administration.activity_account'
                : 'super_administration.activity_owner',
              { values: { name: entry.ownerName ?? removed } },
            )} ·
          {/if}
          {#if entry.details?.fields?.length && lines.length === 0}
            {$t('super_administration.activity_changed', {
              values: { fields: fieldLabelList(translate, entry.details.fields).join(', ') },
            })}
            ·
          {/if}
          {#if entry.details?.userId}
            {$t('super_administration.activity_member', { values: { name: entry.memberName ?? removed } })}
            {#if entry.details.previousRole && entry.details.role}
              ({roleLabel(translate, entry.details.previousRole)} → {roleLabel(translate, entry.details.role)})
            {:else if entry.details.role}
              ({roleLabel(translate, entry.details.role)})
            {/if}
            ·
          {/if}
          {#if entry.details?.personId}
            {$t('super_administration.activity_person', {
              values: { name: entry.personName ?? $t('super_administration.activity_target_removed') },
            })}
            ·
          {/if}
          {#if entry.details?.libraryId}
            {$t('super_administration.activity_library', {
              values: { name: entry.libraryName ?? $t('super_administration.activity_target_removed') },
            })}
            ·
          {/if}
          {#if entry.details?.albumId}
            {$t('super_administration.activity_album', {
              values: { name: entry.albumName ?? $t('super_administration.activity_target_removed') },
            })}
            ·
          {/if}
          {#if entry.details?.count !== undefined}
            {$t('assets_count', { values: { count: entry.details.count } })} ·
          {/if}
          <time datetime={entry.createdAt} title={absolute(entry.createdAt)}>{relative(entry.createdAt)}</time>
        </p>
        {#if lines.length > 0}
          <ul class="mt-1 grid gap-0.5 text-xs" data-testid="super-administration-changes">
            {#each lines as line, index (index)}
              <li>
                <span class="text-muted">{line.label}:</span>
                <span class="line-through decoration-1 opacity-70">{line.from}</span>
                →
                <span class="font-medium">{line.to}</span>
              </li>
            {/each}
          </ul>
        {/if}
      </li>
    {/each}
  </ol>

  {#if failed}
    <p role="alert" class="mt-4 text-sm text-danger">{$t('super_administration.load_error')}</p>
  {:else if loading}
    <p class="mt-4 text-sm text-muted">{$t('loading')}</p>
  {:else if !exhausted}
    <div class="mt-4">
      <Button size="small" color="secondary" onclick={() => void load(entries.at(-1)?.id)}>
        {$t('load_more')}
      </Button>
    </div>
  {/if}
{/snippet}

{#if scope === 'owner'}
  <div aria-label={$t('super_administration.changes_title')}>
    <p class="text-sm text-muted">{$t('super_administration.changes_description')}</p>
    {@render body()}
  </div>
{:else}
  <section class="border-secondary/30 rounded-xl border p-4" aria-label={$t('super_administration.activity_title')}>
    <h2 class="font-semibold">{$t('super_administration.activity_title')}</h2>
    <p class="mt-1 text-sm text-muted">{$t('super_administration.activity_description')}</p>
    {@render body()}
  </section>
{/if}
