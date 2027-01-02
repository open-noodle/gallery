<script lang="ts">
  import { t } from 'svelte-i18n';
</script>

<!-- the shapes of the page while the server counts the files, which takes a moment on a large library -->
<div role="status" class="flex animate-pulse flex-col gap-6">
  <span class="sr-only">{$t('loading')}</span>
  <div class="flex flex-col gap-2.5" aria-hidden="true">
    <div class="h-7 w-72 max-w-full rounded-lg bg-subtle"></div>
    <div class="h-4 w-120 max-w-full rounded-lg bg-subtle"></div>
  </div>
  <div class="flex flex-col gap-3 md:flex-row" aria-hidden="true">
    <div class="h-38 rounded-2xl bg-subtle md:flex-1"></div>
    <div class="h-38 rounded-2xl bg-subtle md:flex-1"></div>
  </div>
  <div class="h-96 rounded-2xl bg-subtle" aria-hidden="true"></div>
</div>
