<script lang="ts">
  // Renders markup from supporter-art.ts only. That module builds it from constants and passes every piece of
  // member text (a name, a photo URL) through escapeXml, so nothing unescaped reaches the page.
  const { svg }: { svg: string } = $props();
</script>

<!-- eslint-disable-next-line svelte/no-at-html-tags -->
{@html svg}
