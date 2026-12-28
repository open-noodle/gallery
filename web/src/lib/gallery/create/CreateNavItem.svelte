<script lang="ts">
  import NavbarItem from '#lib/components/sidebar/sidebar-nav-item.svelte';
  import { CreateRoute } from '#lib/gallery/create/create-route.ts';
  import { mdiAutoFix } from '@mdi/js';
  import { t } from 'svelte-i18n';
</script>

<NavbarItem title={$t('create')} href={CreateRoute.create()} icon={mdiAutoFix} />
