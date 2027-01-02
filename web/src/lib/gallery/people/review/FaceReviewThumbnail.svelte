<script lang="ts">
  import { getVideoFaceCropUrl } from '#lib/gallery/people/video-face-crop.ts';
  import type { FaceReviewFaceDto } from '@immich/sdk';

  interface Props {
    face: FaceReviewFaceDto;
    alt?: string;
  }

  let { face, alt = '' }: Props = $props();
</script>

<!-- The server's crop, from photos and videos alike. -->
<img src={getVideoFaceCropUrl(face.assetFaceId, face)} {alt} class="size-full object-cover" draggable="false" />
