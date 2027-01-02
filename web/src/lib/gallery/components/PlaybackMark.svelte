<script lang="ts">
  import { Icon, LoadingSpinner } from '@immich/ui';
  import { mdiAlertCircle } from '@mdi/js';
  import { Duration } from 'luxon';

  // The mark on a thumbnail that plays: a video always shows its length, a Live Photo is a photo until you point at it.

  interface Props {
    /** False for a Live Photo. */
    isVideo: boolean;
    /** 0 when the length is not known. */
    seconds?: number;
    icon: string;
    status?: 'loading' | 'error';
    /** Pointing at the mark plays: it has to be above the thumbnail's link. */
    interactive?: boolean;
    onEnter: () => void;
    onLeave: () => void;
  }

  let { isVideo, seconds = 0, icon, status, interactive = false, onEnter, onLeave }: Props = $props();

  const hasHours = $derived(seconds >= 3600);
  const length = $derived(Duration.fromObject({ seconds }).toFormat(hasHours ? 'h:mm:ss' : 'm:ss'));

  // The length is what tells a video apart: where the room is short, the play mark goes first. The other corner has the
  // selection check while pointing or selected, and otherwise the space badge: a narrow photo has the length below it.
  const iconFit = $derived(
    hasHours
      ? '@max-[74px]:hidden @max-[106px]:group-hover:hidden @max-[106px]:group-data-selected:hidden @max-[106px]:group-has-data-space-badge:hidden'
      : '@max-[62px]:hidden @max-[94px]:group-hover:hidden @max-[94px]:group-data-selected:hidden @max-[94px]:group-has-data-space-badge:hidden',
  );
  const markFit = $derived(
    hasHours
      ? '@max-[92px]:group-hover:mt-8 @max-[92px]:group-data-selected:mt-8 @max-[92px]:group-has-data-space-badge:mt-8'
      : '@max-[80px]:group-hover:mt-8 @max-[80px]:group-data-selected:mt-8 @max-[80px]:group-has-data-space-badge:mt-8',
  );
</script>

<div class={['@container absolute inset-x-0 top-0 flex justify-end', interactive ? 'z-3' : 'z-1']}>
  <!-- svelte-ignore a11y_no_static_element_interactions -->
  <div
    data-testid="playback-mark"
    class={[
      'me-1 mt-1 h-4.5 items-center gap-0.5 rounded-full bg-black/55 px-1 text-[11px]/none font-medium text-white tabular-nums',
      isVideo ? ['flex', markFit] : 'hidden group-hover:flex group-focus-visible:flex',
      { 'pointer-events-auto': interactive },
    ]}
    onmouseenter={onEnter}
    onmouseleave={onLeave}
  >
    {#if isVideo && seconds}
      <span class="ps-0.5">{length}</span>
    {/if}
    <span class={isVideo && seconds ? iconFit : ''} aria-hidden="true">
      {#if status === 'loading'}
        <LoadingSpinner size="tiny" />
      {:else if status === 'error'}
        <Icon icon={mdiAlertCircle} size="14" class="text-red-400" />
      {:else}
        <Icon {icon} size="14" />
      {/if}
    </span>
  </div>
</div>
