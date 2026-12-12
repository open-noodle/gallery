<script lang="ts">
  import SuperAdministrationRoles from '#lib/gallery/super-administration/SuperAdministrationRoles.svelte';
  import SuperAdministrationThumbnail from '#lib/gallery/super-administration/SuperAdministrationThumbnail.svelte';
  import {
    SuperAdministrationError,
    enterSuperAdministration,
    exitSuperAdministration,
    listPreviewPhotos,
    updatePreviewPhotoDate,
    type PreviewPhoto,
  } from '#lib/gallery/super-administration/super-administration.query.ts';
  import { Button, Icon } from '@immich/ui';
  import { mdiShieldAccountOutline } from '@mdi/js';
  import { DateTime } from 'luxon';
  import { onDestroy } from 'svelte';
  import { t } from 'svelte-i18n';

  const { actor, actorId }: { actor: string; actorId: string } = $props();
  let token = $state('');
  let key = $state('');
  let search = $state('');
  let appliedSearch = '';
  let page = $state(0);
  let hasMore = $state(false);
  let photos = $state<PreviewPhoto[]>([]);
  let busy = $state(false);
  let loading = $state(false);
  let selected = $state<PreviewPhoto>();
  let date = $state('');
  let zone = $state('UTC');
  let status = $state<'entry' | 'expired' | 'load' | 'save' | 'saved' | 'sidecar' | 'date'>();
  let pendingList: AbortController | undefined;
  let expiration: ReturnType<typeof setTimeout> | undefined;
  let disposed = false;

  const clearSession = () => {
    const priorToken = token;
    token = '';
    key = '';
    pendingList?.abort();
    clearTimeout(expiration);
    photos = [];
    selected = undefined;
    date = '';
    search = '';
    appliedSearch = '';
    page = 0;
    hasMore = false;
    loading = false;
    if (priorToken) {
      void exitSuperAdministration(priorToken).catch(() => {});
    }
  };

  onDestroy(() => {
    disposed = true;
    clearSession();
  });

  const expire = () => {
    clearSession();
    status = 'expired';
  };

  const loadPhotos = async (nextPage = 0) => {
    if (!token) {
      return;
    }
    pendingList?.abort();
    const controller = new AbortController();
    pendingList = controller;
    loading = true;
    try {
      const result = await listPreviewPhotos(token, appliedSearch, nextPage, controller.signal);
      if (!controller.signal.aborted) {
        photos = result.photos;
        hasMore = result.hasMore;
        page = nextPage;
      }
    } catch (error) {
      if (!controller.signal.aborted) {
        if (error instanceof SuperAdministrationError && [401, 403].includes(error.status)) {
          expire();
        } else {
          status = 'load';
        }
      }
    } finally {
      if (pendingList === controller && !controller.signal.aborted) {
        loading = false;
      }
    }
  };

  const enter = async (event: SubmitEvent) => {
    event.preventDefault();
    busy = true;
    status = undefined;
    const input = key.trim();
    key = '';
    try {
      const context = await enterSuperAdministration(input);
      if (disposed) {
        await exitSuperAdministration(context.token);
        return;
      }
      token = context.token;
      expiration = setTimeout(expire, Math.max(0, Date.parse(context.expiresAt) - Date.now()));
      await loadPhotos();
    } catch {
      status = 'entry';
    } finally {
      busy = false;
    }
  };

  const dateInPhotoZone = (photo: PreviewPhoto) => {
    const stamp = DateTime.fromISO(photo.dateTimeOriginal ?? photo.fileCreatedAt, { zone: 'UTC' });
    const localized = stamp.setZone(photo.timeZone ?? 'UTC');
    return localized.isValid ? localized : stamp;
  };

  const selectPhoto = (photo?: PreviewPhoto) => {
    selected = photo;
    status = undefined;
    if (photo) {
      const time = dateInPhotoZone(photo);
      zone = time.zoneName ?? 'UTC';
      date = time.toFormat("yyyy-MM-dd'T'HH:mm:ss");
    }
  };

  const save = async (event: SubmitEvent) => {
    event.preventDefault();
    if (!selected || !token) {
      return;
    }
    const edited = DateTime.fromISO(date, { zone });
    const iso = edited.toISO();
    if (!iso || ![edited.toFormat("yyyy-MM-dd'T'HH:mm"), edited.toFormat("yyyy-MM-dd'T'HH:mm:ss")].includes(date)) {
      status = 'date';
      return;
    }
    busy = true;
    status = undefined;
    const activeToken = token;
    try {
      const result = await updatePreviewPhotoDate(activeToken, selected.id, iso);
      if (token === activeToken) {
        selected = undefined;
        status = result.sidecarQueued ? 'saved' : 'sidecar';
        await loadPhotos(page);
      }
    } catch (error) {
      if (error instanceof SuperAdministrationError && [401, 403].includes(error.status)) {
        expire();
      } else if (token === activeToken) {
        status = 'save';
      }
    } finally {
      busy = false;
    }
  };
</script>

<div class="mx-auto flex w-full max-w-7xl flex-col gap-5 px-4 pb-8 sm:px-6">
  {#if status}
    <p role="status" class="border-secondary/30 bg-secondary/10 rounded-lg border px-4 py-3 text-sm">
      {$t(`super_administration.${status}`)}
    </p>
  {/if}

  {#if !token}
    <section class="border-secondary/30 mt-6 w-full max-w-md rounded-2xl border p-6 sm:p-8">
      <div class="mb-4 inline-flex rounded-xl bg-primary/10 p-3 text-primary">
        <Icon icon={mdiShieldAccountOutline} size="26" />
      </div>
      <h2 class="text-xl font-semibold">{$t('super_administration.enter')}</h2>
      <p class="mt-2 text-sm text-muted">{$t('super_administration.enter_description')}</p>
      <form class="mt-6 flex flex-col items-start gap-3" onsubmit={enter}>
        <label class="grid w-full gap-1.5 text-sm font-medium">
          {$t('super_administration.access_key')}
          <input
            class="border-secondary/40 rounded-lg border bg-transparent px-3 py-2"
            type="password"
            autocomplete="off"
            autocapitalize="off"
            spellcheck="false"
            bind:value={key}
            required
          />
        </label>
        <Button type="submit" disabled={busy}>{$t('super_administration.enter')}</Button>
      </form>
    </section>
  {:else}
    <div
      class="sticky top-0 z-10 flex flex-wrap items-center justify-between gap-3 rounded-xl border border-amber-500/40 bg-amber-50 px-4 py-3 text-amber-950 dark:bg-amber-950 dark:text-amber-100"
    >
      <div class="flex items-center gap-2">
        <Icon icon={mdiShieldAccountOutline} size="22" />
        <span class="font-semibold">{$t('super_administration.active_as', { values: { actor } })}</span>
      </div>
      <Button
        size="small"
        color="secondary"
        onclick={() => {
          clearSession();
          status = undefined;
        }}
      >
        {$t('super_administration.exit')}
      </Button>
    </div>

    <div class="grid items-start gap-5 lg:grid-cols-[minmax(0,1fr)_minmax(16rem,20rem)]">
      <section class="min-w-0" aria-label={$t('super_administration.photos')}>
        <form
          class="mb-4 flex items-end gap-2"
          onsubmit={(event) => {
            event.preventDefault();
            appliedSearch = search.trim();
            selectPhoto();
            void loadPhotos();
          }}
        >
          <label class="grid min-w-0 grow gap-1.5 text-sm font-medium">
            {$t('super_administration.photos')}
            <input
              class="border-secondary/40 min-w-0 rounded-lg border bg-transparent px-3 py-2"
              type="search"
              maxlength="160"
              placeholder={$t('super_administration.search_placeholder')}
              bind:value={search}
            />
          </label>
          <Button type="submit" disabled={loading || busy}>{$t('search')}</Button>
        </form>

        {#if photos.length}
          <div class="grid grid-cols-2 gap-3 sm:grid-cols-3 xl:grid-cols-4" aria-busy={loading}>
            {#each photos as photo (photo.id)}
              <button
                type="button"
                class="border-secondary/30 min-w-0 overflow-hidden rounded-xl border text-start hover:border-primary focus-visible:outline-primary aria-pressed:border-primary"
                aria-pressed={selected?.id === photo.id}
                onclick={() => selectPhoto(photo)}
                disabled={busy}
              >
                <div class="aspect-4/3 bg-primary/5"><SuperAdministrationThumbnail {token} id={photo.id} /></div>
                <div class="grid gap-0.5 px-3 py-2">
                  <span class="truncate text-sm font-semibold" title={photo.originalFileName}
                    >{photo.originalFileName}</span
                  >
                  <span class="truncate text-xs text-muted">{photo.ownerName}</span>
                </div>
              </button>
            {/each}
          </div>
        {:else}
          <p class="border-secondary/30 rounded-xl border px-5 py-8 text-sm text-muted">
            {$t(loading ? 'loading' : 'super_administration.no_photos')}
          </p>
        {/if}

        {#if hasMore || page > 0}
          <div class="mt-4 flex justify-between gap-2">
            <Button
              color="secondary"
              disabled={page === 0 || loading || busy}
              onclick={() => {
                selectPhoto();
                void loadPhotos(page - 1);
              }}
            >
              {$t('previous')}
            </Button>
            <Button
              color="secondary"
              disabled={!hasMore || loading || busy}
              onclick={() => {
                selectPhoto();
                void loadPhotos(page + 1);
              }}
            >
              {$t('next')}
            </Button>
          </div>
        {/if}
      </section>

      {#if selected}
        <section
          class="border-secondary/30 row-start-1 overflow-hidden rounded-xl border lg:col-start-2"
          aria-label={$t('edit_date')}
        >
          <div class="aspect-video bg-primary/5">
            <SuperAdministrationThumbnail {token} id={selected.id} alt={selected.originalFileName} />
          </div>
          <div class="p-4">
            <h2 class="font-semibold break-all">{selected.originalFileName}</h2>
            <p class="mt-0.5 text-sm text-muted">
              {$t('super_administration.owned_by', { values: { owner: selected.ownerName } })}
            </p>
            <form class="mt-4 grid gap-3" onsubmit={save}>
              <label class="grid gap-1 text-sm font-medium">
                {$t('date_time_original')}
                <input
                  class="border-secondary/40 w-full rounded-lg border bg-transparent px-3 py-2"
                  type="datetime-local"
                  step="1"
                  bind:value={date}
                  required
                  disabled={busy}
                />
                <span class="text-xs font-normal text-muted">{zone}</span>
              </label>
              <Button type="submit" disabled={busy}>{$t('super_administration.save_date')}</Button>
            </form>
          </div>
        </section>
      {/if}
    </div>

    <SuperAdministrationRoles {token} {actorId} onExpire={expire} />
  {/if}
</div>
