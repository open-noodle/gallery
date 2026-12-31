<script lang="ts">
  import GetAppPage from '#lib/gallery/demo/GetAppPage.svelte';
  import { page } from '$app/state';
</script>

<GetAppPage fromQr={page.url.searchParams.get('from') === 'qr'} />
