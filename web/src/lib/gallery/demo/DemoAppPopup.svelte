<script lang="ts">
  import Qrcode from '#lib/components/shared-components/Qrcode.svelte';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { isAssetViewerRoute } from '#lib/utils/navigation.ts';
  import { detectPlatform, isDismissed } from '#lib/utils/open-in-app.ts';
  import { IconButton, appStoreBadge, playStoreBadge } from '@immich/ui';
  import { mdiClose } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';
  import { page } from '$app/state';

  // Demo only: invites visitors to open the same demo in the mobile app, whose sign-in screen has a demo button.
  // It floats over the page on purpose. The earlier full-width banner moved every page's layout and was removed.
  interface Props {
    delay?: number;
  }

  let { delay = 6000 }: Props = $props();

  const APP_STORE_URL = 'https://apps.apple.com/us/app/noodle-gallery/id6761776289';
  const PLAY_STORE_URL = 'https://play.google.com/store/apps/details?id=de.opennoodle.gallery';
  const DISMISSAL_KEY = 'gallery.demoAppPopup.dismissedUntil';
  const DISMISSAL_DAYS = 7;

  const platform = detectPlatform(navigator.userAgent, navigator.maxTouchPoints);
  let ready = $state(false);
  let dismissed = $state(isDismissed(localStorage.getItem(DISMISSAL_KEY), new Date()));

  const visible = $derived(
    ready && !dismissed && authManager.isDemo && authManager.authenticated && !isAssetViewerRoute(page),
  );

  onMount(() => {
    const timer = setTimeout(() => (ready = true), delay);
    return () => clearTimeout(timer);
  });

  const dismiss = () => {
    dismissed = true;
    localStorage.setItem(DISMISSAL_KEY, new Date(Date.now() + DISMISSAL_DAYS * 24 * 60 * 60 * 1000).toISOString());
  };
</script>

{#if visible}
  <div
    role="region"
    aria-label={$t('demo_app_popup_title')}
    class="demo-app-popup fixed inset-e-16 bottom-6 z-40 w-92 rounded-2xl border bg-light p-4 text-dark shadow-xl max-sm:inset-x-3 max-sm:bottom-3 max-sm:w-auto dark:border-white/10 dark:bg-gray-900"
  >
    <div class="flex items-start gap-3">
      <img src="/apple-icon-180.png" alt="" class="size-10 shrink-0 rounded-[9px] ring-1 ring-black/5" />
      <div class="min-w-0 flex-1">
        <p class="font-semibold">{$t('demo_app_popup_title')}</p>
        <p class="mt-1 text-sm text-gray-600 dark:text-gray-300">
          {$t('demo_app_popup_description', { values: { button: $t('login_form_try_demo') } })}
        </p>
      </div>
      <IconButton
        aria-label={$t('demo_app_popup_dismiss')}
        icon={mdiClose}
        variant="ghost"
        shape="round"
        size="small"
        color="secondary"
        onclick={dismiss}
        class="-me-2 -mt-2 shrink-0"
      />
    </div>

    <div class="mt-3 flex items-center gap-4">
      {#if !platform}
        <div class="shrink-0 overflow-hidden rounded-lg border bg-white dark:border-transparent">
          <Qrcode value={`${page.url.origin}/install`} width={112} alt={$t('demo_app_popup_scan')} />
        </div>
      {/if}
      <div class={['flex min-w-0 flex-1 flex-col gap-2', platform && 'items-center']}>
        {#if platform !== 'android'}
          <a href={APP_STORE_URL} target="_blank" rel="noreferrer">
            <img src={appStoreBadge} alt="App Store" class="h-11 w-auto" />
          </a>
        {/if}
        {#if platform !== 'ios'}
          <a href={PLAY_STORE_URL} target="_blank" rel="noreferrer">
            <img src={playStoreBadge} alt="Google Play" class="h-11 w-auto" />
          </a>
        {/if}
      </div>
    </div>
  </div>
{/if}

<style>
  @media (prefers-reduced-motion: no-preference) {
    .demo-app-popup {
      animation: rise 0.3s cubic-bezier(0.32, 0.72, 0, 1);
    }
  }
  @keyframes rise {
    from {
      opacity: 0;
      transform: translateY(1rem);
    }
  }
</style>
