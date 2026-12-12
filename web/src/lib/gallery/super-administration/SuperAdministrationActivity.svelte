<script lang="ts">
  import {
    listActivity,
    type SuperAdministrationActivity,
  } from '#lib/gallery/super-administration/super-administration.query.ts';
  import { Route } from '#lib/route.ts';
  import { Button } from '@immich/ui';
  import { DateTime } from 'luxon';
  import { onMount } from 'svelte';
  import { locale, t, type Translations } from 'svelte-i18n';

  // The super-administration audit log: every change a super-administrator made to someone else's photos, albums or
  // Spaces, and every role change, newest first. Readable by role holders only.
  const pageSize = 50;

  let entries = $state<SuperAdministrationActivity[]>([]);
  let loading = $state(true);
  let failed = $state(false);
  let exhausted = $state(false);

  const load = async (before?: string) => {
    loading = true;
    failed = false;
    try {
      const page = await listActivity({ before });
      entries = before ? [...entries, ...page] : page;
      exhausted = page.length < pageSize;
    } catch {
      failed = true;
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

  const fieldLabels = new Map<string, Translations>([
    ['dateTimeOriginal', 'date'],
    ['description', 'description'],
    ['latitude', 'location'],
    ['longitude', 'location'],
    ['rating', 'rating'],
    ['visibility', 'visibility'],
    ['isFavorite', 'favorite'],
    ['name', 'name'],
  ]);

  const fields = (names: string[]) => [
    ...new Set(
      names.map((name) => {
        const label = fieldLabels.get(name);
        return label ? $t(label) : name;
      }),
    ),
  ];

  const roleLabels = new Map<string, Translations>([
    ['owner', 'owner'],
    ['editor', 'role_editor'],
    ['viewer', 'role_viewer'],
  ]);
  const roleLabel = (role: string) => {
    const label = roleLabels.get(role);
    return label ? $t(label) : role;
  };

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

<section class="border-secondary/30 rounded-xl border p-4" aria-label={$t('super_administration.activity_title')}>
  <h2 class="font-semibold">{$t('super_administration.activity_title')}</h2>
  <p class="mt-1 text-sm text-muted">{$t('super_administration.activity_description')}</p>

  {#if entries.length === 0 && !loading && !failed}
    <p class="mt-4 text-sm text-muted">{$t('super_administration.activity_empty')}</p>
  {/if}

  <ol class="mt-4 grid gap-3" data-testid="super-administration-activity">
    {#each entries as entry (entry.id)}
      {const link = href(entry)}
      {const target = entry.targetName ?? entry.details?.name}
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
          {#if entry.ownerId && entry.ownerId !== entry.actorId}
            {$t(
              entry.operation.startsWith('role.')
                ? 'super_administration.activity_account'
                : 'super_administration.activity_owner',
              { values: { name: entry.ownerName ?? removed } },
            )} ·
          {/if}
          {#if entry.details?.fields?.length}
            {$t('super_administration.activity_changed', {
              values: { fields: fields(entry.details.fields).join(', ') },
            })}
            ·
          {/if}
          {#if entry.details?.userId}
            {$t('super_administration.activity_member', { values: { name: entry.memberName ?? removed } })}
            {#if entry.details.role}
              ({roleLabel(entry.details.role)})
            {/if}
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
</section>
