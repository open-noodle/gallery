<script lang="ts">
  import { getVideoFaceCropUrl } from '#lib/gallery/people/video-face-crop.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { getFaceCropTransform, type FaceBox } from '#lib/utils/people-utils.ts';
  import { AssetMediaSize } from '@immich/sdk';

  interface Props {
    /** `videoFrameTime` is set, or null, only for a video face, whose box is on a frame of its own (#1363). */
    face: FaceBox & { assetId: string; assetFaceId?: string; videoFrameTime?: number | null };
    label: string;
    class?: string;
  }

  let { face, label, class: className = '' }: Props = $props();

  const serverCrop = $derived(
    face.assetFaceId && face.videoFrameTime !== undefined ? getVideoFaceCropUrl(face.assetFaceId, face) : undefined,
  );
  const url = $derived(serverCrop ?? getAssetMediaUrl({ id: face.assetId, size: AssetMediaSize.Preview }));
  const transform = $derived(
    serverCrop ? { backgroundSize: 'cover', backgroundPosition: 'center' } : getFaceCropTransform(face),
  );
</script>

<div
  role="img"
  aria-label={label}
  data-testid="face-crop"
  class="aspect-square w-full overflow-hidden rounded-lg bg-gray-200 bg-no-repeat dark:bg-gray-800 {className}"
  style="background-image: url('{url}'); background-size: {transform.backgroundSize}; background-position: {transform.backgroundPosition};"
></div>
