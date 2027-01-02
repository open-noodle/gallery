<script lang="ts">
  import { privateMode } from '#lib/gallery/private-mode/private-mode.svelte.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { Icon } from '@immich/ui';
  import { mdiLockOpenVariantOutline } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  /**
  The top bar's private-mode mark (the quiet lock): nothing while locked, so nobody beside the user learns that
  something is hidden; while unlocked, an open lock in a ring that empties as the unlock runs out (full for "until I
  lock"). Clicking it locks at once. Rendered by `NavigationBar.svelte`, which also makes it load the state.
  */
  const RADIUS = 17;
  const CIRCUMFERENCE = 2 * Math.PI * RADIUS;

  onMount(() => privateMode.load());

  const visible = $derived(privateMode.showControls && privateMode.unlocked);
  const dashOffset = $derived(CIRCUMFERENCE * (1 - privateMode.fraction));
  const label = $derived(
    privateMode.remainingMinutes === undefined
      ? $t('private_mode_unlocked_until_locked')
      : $t('private_mode_unlocked_remaining', { values: { minutes: privateMode.remainingMinutes } }),
  );

  let isLocking = $state(false);

  const handleLock = async () => {
    isLocking = true;
    try {
      await privateMode.lock();
    } catch (error) {
      handleError(error, $t('private_mode_error_update'));
    } finally {
      isLocking = false;
    }
  };
</script>

{#if visible}
  <button
    type="button"
    class="relative flex size-10 shrink-0 items-center justify-center rounded-full text-primary hover:bg-primary/10 focus-visible:ring-2 focus-visible:ring-primary focus-visible:outline-none"
    title={label}
    aria-label={label}
    disabled={isLocking}
    onclick={handleLock}
    data-testid="private-mode-lock-ring"
  >
    <svg class="absolute inset-0 size-10 -rotate-90" viewBox="0 0 40 40" aria-hidden="true">
      <circle cx="20" cy="20" r={RADIUS} fill="none" stroke="currentColor" stroke-width="2.5" class="opacity-20" />
      <circle
        cx="20"
        cy="20"
        r={RADIUS}
        fill="none"
        stroke="currentColor"
        stroke-width="2.5"
        stroke-linecap="round"
        stroke-dasharray={CIRCUMFERENCE}
        stroke-dashoffset={dashOffset}
        class="transition-[stroke-dashoffset] duration-1000 ease-linear"
        data-testid="private-mode-ring-progress"
      />
    </svg>
    <Icon icon={mdiLockOpenVariantOutline} size="20" aria-hidden />
  </button>
{/if}
