<script lang="ts">
  import { Route } from '#lib/route.ts';
  import { Button } from '@immich/ui';
  import { mdiFaceRecognition } from '@mdi/js';
  import { t } from 'svelte-i18n';
</script>

<Button
  leadingIcon={mdiFaceRecognition}
  href={Route.faceReview()}
  size="small"
  variant="ghost"
  color="secondary"
  class="shrink-0 whitespace-nowrap"
  data-testid="face-review-link"
>
  {$t('face_review')}
</Button>
