<script lang="ts">
  import AuthPageLayout from '#lib/components/layouts/AuthPageLayout.svelte';
  import { detectPlatform } from '#lib/utils/open-in-app.ts';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';
  import StoreBadge from './StoreBadge.svelte';
  import { STORES, trackAppEvent, trackStoreOpened } from './app-events.ts';

  // Where the demo pop-up's QR code leads: phones go on to their own store, anything else picks one here.
  interface Props {
    fromQr: boolean;
    redirect?: (url: string) => void;
  }

  let { fromQr, redirect = (url) => location.replace(url) }: Props = $props();

  const REDIRECTED_KEY = 'gallery.getApp.redirected';
  const platform = detectPlatform(navigator.userAgent, navigator.maxTouchPoints);
  const from = $derived(fromQr ? 'qr' : 'link');

  onMount(async () => {
    // Coming back from the store, or a phone reopening its tabs, reloads this page: neither is a new scan.
    if (sessionStorage.getItem(REDIRECTED_KEY)) {
      return;
    }
    sessionStorage.setItem(REDIRECTED_KEY, 'true');
    await Promise.all([
      fromQr && trackAppEvent('App QR scanned', { device: platform ?? 'other' }),
      platform && trackStoreOpened(platform, from),
    ]);
    if (platform) {
      redirect(STORES[platform].url);
    }
  });
</script>

<svelte:head>
  <title>{$t('install_app_title')}</title>
  <meta name="robots" content="noindex" />
</svelte:head>

<AuthPageLayout title={$t('install_app_title')}>
  <p class="text-center">
    {$t('demo_app_popup_description', { values: { button: $t('login_form_try_demo') } })}
  </p>
  <div class="mt-6 flex flex-wrap items-center justify-center gap-4">
    {#if platform !== 'android'}
      <StoreBadge platform="ios" {from} class="h-14" />
    {/if}
    {#if platform !== 'ios'}
      <StoreBadge platform="android" {from} class="h-14" />
    {/if}
  </div>
</AuthPageLayout>
