<script lang="ts">
  import { lang } from '#lib/stores/preferences.store.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { AssetMediaSize } from '@immich/sdk';
  import type { Box } from './overview-layout';
  import { flatColor, type OverviewPhoto } from './overview-picks';
  import { dayName, weekday } from './overview-text';

  interface Props {
    photo: OverviewPhoto;
    /** Drawn large: worth the sharper rendition. */
    large?: boolean;
    box?: Box;
    /** Fades out towards the end of the row. */
    melting?: boolean;
    /** A shade under the text of the card. */
    shade?: string;
    disabled?: boolean;
    /** Shows the day, and opens All at the photo. */
    onOpen?: (photo: OverviewPhoto) => void;
  }

  let { photo, large = false, box, melting = false, shade, disabled = false, onOpen }: Props = $props();

  let loadedId: string | undefined = $state();
  const url = $derived(
    getAssetMediaUrl({
      id: photo.id,
      size: large ? AssetMediaSize.Preview : AssetMediaSize.Thumbnail,
      cacheKey: photo.thumbhash,
    }),
  );
</script>

{#snippet picture()}
  <span class={['absolute inset-0', { 'overview-melting': melting }]}>
    <!-- Decorative: the card and the button carry the names. -->
    <img
      src={url}
      alt=""
      draggable="false"
      loading="lazy"
      class={[
        'overview-picture absolute inset-0 size-full object-cover',
        loadedId === photo.id ? 'opacity-100' : 'opacity-0',
      ]}
      onload={() => (loadedId = photo.id)}
    />
    {#if shade}
      <span
        class="absolute inset-0"
        style:background={`linear-gradient(transparent 35%, color-mix(in srgb, ${shade} 94%, transparent))`}
      ></span>
    {/if}
  </span>
{/snippet}

{#if onOpen && box}
  <!-- Out of the tab order: a row of photos would put twenty stops between two months. The card itself is one. -->
  <button
    type="button"
    tabindex="-1"
    {disabled}
    aria-label={dayName($lang, photo.date)}
    data-testid="overview-photo"
    data-photo-id={photo.id}
    class="group/photo absolute z-3 block overflow-hidden text-start disabled:cursor-default"
    style:left="{box.left}px"
    style:top="{box.top}px"
    style:width="{box.width}px"
    style:height="{box.height}px"
    style:background={melting ? undefined : flatColor(photo)}
    onclick={() => onOpen(photo)}
  >
    {@render picture()}
    <span
      class={[
        'pointer-events-none absolute z-1 text-xs/4 font-semibold text-white/80 [text-shadow:0_0_5px_#000a,0_1px_2px_#0009] group-hover/photo:text-white',
        shade ? 'inset-s-[18px] top-3' : 'inset-s-2.5 top-2',
      ]}
    >
      <span class="hidden group-hover/photo:inline">{weekday($lang, photo.date)}</span>
      {Number(photo.date.slice(-2))}
    </span>
  </button>
{:else}
  <span
    class="absolute block overflow-hidden"
    style:left="{box?.left ?? 0}px"
    style:top="{box?.top ?? 0}px"
    style:width={box ? `${box.width}px` : '100%'}
    style:height={box ? `${box.height}px` : '100%'}
    style:background={flatColor(photo)}
  >
    {@render picture()}
  </span>
{/if}

<style>
  .overview-picture {
    transition:
      opacity 240ms,
      transform 500ms cubic-bezier(0.2, 0.7, 0.2, 1);
  }
  @media (hover: hover) {
    button:enabled:hover .overview-picture {
      transform: scale(1.05);
    }
  }
  .overview-melting {
    mask-image: linear-gradient(90deg, #000 62%, transparent);
  }
  @media (prefers-reduced-motion: reduce) {
    .overview-picture {
      transition: none;
    }
  }
</style>
