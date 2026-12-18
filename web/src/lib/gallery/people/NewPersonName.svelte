<script lang="ts">
  /** The name a staged new person will get, shown under its face until "Done" (#1367). */
  let { name }: { name: string } = $props();
</script>

<p class="relative mt-1 truncate font-medium" title={name} data-testid="staged-person-name">{name}</p>
