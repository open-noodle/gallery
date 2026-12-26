<script lang="ts">
  import MarkupLayer from '#lib/gallery/edit/MarkupLayer.svelte';
  import { markupTools } from '#lib/gallery/edit/editor-markup.svelte.ts';
  import { imageAdjustManager } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
</script>

<!-- What is drawn over the photo in the editor. -->
<MarkupLayer
  tools={markupTools}
  isActive={imageAdjustManager.mode === 'markup' || imageAdjustManager.mode === 'lenses'}
  isShown={!imageAdjustManager.isComparing && !imageAdjustManager.isShowingDepth}
/>
