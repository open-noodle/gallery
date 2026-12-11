<script lang="ts">
  import { getPreviewThumbnail } from '#lib/gallery/super-administration/super-administration.query.ts';
  import { Icon } from '@immich/ui';
  import { mdiImageOutline } from '@mdi/js';

  const { token, id, alt = '' }: { token: string; id: string; alt?: string } = $props();
  let source = $state('');

  $effect(() => {
    const controller = new AbortController();
    let objectUrl: string | undefined;
    source = '';
    void getPreviewThumbnail(token, id, controller.signal)
      .then((blob) => {
        if (!controller.signal.aborted) {
          objectUrl = URL.createObjectURL(blob);
          source = objectUrl;
        }
      })
      .catch(() => {});
    return () => {
      controller.abort();
      if (objectUrl) {
        URL.revokeObjectURL(objectUrl);
      }
    };
  });
</script>

{#if source}
  <img class="size-full object-cover" src={source} {alt} />
{:else}
  <div class="grid size-full place-items-center text-muted" aria-hidden="true">
    <Icon icon={mdiImageOutline} size="28" />
  </div>
{/if}
