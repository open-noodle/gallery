<script lang="ts">
  import { dateFormats } from '#lib/constants.ts';
  import { getSuggestionAssetHref } from '#lib/gallery/people/suggestion-asset-href.ts';
  import { getVideoFaceFrameUrl } from '#lib/gallery/people/video-face-crop.ts';
  import { getContentMetrics } from '#lib/gallery/utils/content-metrics.ts';
  import { frameAroundFace } from '#lib/gallery/utils/face-frame.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { getBoundingBox } from '#lib/utils/people-utils.ts';
  import { AssetMediaSize, type FaceReviewFaceDto } from '@immich/sdk';
  import { IconButton, Link, Modal, ModalBody, shortcuts } from '@immich/ui';
  import { mdiChevronLeft, mdiChevronRight } from '@mdi/js';
  import { DateTime } from 'luxon';
  import { locale, t } from 'svelte-i18n';

  interface Props {
    faces: FaceReviewFaceDto[];
    index: number;
    onClose: () => void;
  }

  let { faces, index: initialIndex, onClose }: Props = $props();

  // svelte-ignore state_referenced_locally
  let index = $state(initialIndex);
  let image = $state<HTMLImageElement>();
  let loadedId = $state<string>();
  let windowWidth = $state(0);
  let windowHeight = $state(0);

  const face = $derived(faces[index]);
  // a face found by sampling a video has its box on the frame it was found in, not on the poster
  const url = $derived(
    typeof face.videoFrameTime === 'number'
      ? getVideoFaceFrameUrl(face.assetFaceId, face)
      : getAssetMediaUrl({ id: face.assetId, size: AssetMediaSize.Preview }),
  );
  const date = $derived.by(() => {
    const parsed = DateTime.fromISO(face.fileCreatedAt ?? '', { zone: 'UTC', locale: $locale ?? undefined });
    return parsed.isValid ? parsed.toLocaleString(dateFormats.album) : undefined;
  });
  const frame = $derived.by(() => {
    // read so that a resized window measures the photo again
    void [windowWidth, windowHeight];
    // null: that moment of the video is trimmed away, so the box would frame something else
    if (!image || loadedId !== face.assetFaceId || face.videoFrameTime === null) {
      return;
    }
    const [box] = getBoundingBox([{ ...face, id: face.assetFaceId }], getContentMetrics(image));
    return box && frameAroundFace(box);
  });

  const step = (delta: number) => (index = (index + delta + faces.length) % faces.length);
</script>

<svelte:window bind:innerWidth={windowWidth} bind:innerHeight={windowHeight} />
<svelte:document
  {@attach shortcuts([
    { shortcut: { key: 'ArrowLeft' }, onShortcut: () => step(-1) },
    { shortcut: { key: 'ArrowRight' }, onShortcut: () => step(1) },
    { shortcut: { key: 'p' }, onShortcut: () => onClose() },
  ])}
/>

<Modal title={date ?? $t('face_review_show_photo')} size="giant" {onClose}>
  <ModalBody>
    <div class="flex flex-col gap-3 pb-4">
      <div class="relative mx-auto overflow-hidden rounded-lg">
        <img
          bind:this={image}
          src={url}
          alt={$t('face_review_photo_alt')}
          class="max-h-[calc(100dvh-14rem)] w-auto object-contain"
          data-testid="face-review-photo"
          onload={() => (loadedId = face.assetFaceId)}
        />
        {#if frame}
          <!-- the huge shadow dims everything around the face -->
          <div
            class="pointer-events-none absolute rounded-lg shadow-[0_0_0_9999px_rgba(0,0,0,0.45)] outline-3 outline-white"
            style="top: {frame.top}px; left: {frame.left}px; width: {frame.width}px; height: {frame.height}px;"
            data-testid="face-review-photo-frame"
          ></div>
        {/if}
      </div>
      <div class="flex items-center justify-between gap-2">
        {#if faces.length > 1}
          <div class="flex items-center gap-1">
            <IconButton
              variant="ghost"
              shape="round"
              color="secondary"
              icon={mdiChevronLeft}
              aria-label={$t('previous')}
              onclick={() => step(-1)}
            />
            <span class="text-sm tabular-nums">
              {$t('face_suggestion_progress', { values: { current: index + 1, total: faces.length } })}
            </span>
            <IconButton
              variant="ghost"
              shape="round"
              color="secondary"
              icon={mdiChevronRight}
              aria-label={$t('next')}
              onclick={() => step(1)}
            />
          </div>
        {:else}
          <span></span>
        {/if}
        <Link href={getSuggestionAssetHref(face.assetId)} target="_blank">{$t('face_suggestion_open_photo')}</Link>
      </div>
    </div>
  </ModalBody>
</Modal>
