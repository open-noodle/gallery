<script lang="ts">
  import type { ComponentProps } from 'svelte';
  import SharpPhoto from './SharpPhoto.svelte';
  import { sizePhotos } from './photo-size.svelte';

  const props: ComponentProps<typeof SharpPhoto> = $props();
  sizePhotos();
</script>

<SharpPhoto {...props} />
