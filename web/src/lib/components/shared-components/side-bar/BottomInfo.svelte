<script lang="ts">
  import { galleryShowsFutoBackups } from '#lib/gallery/futo-backups.ts';
  import SupporterBadge from '#lib/gallery/supporter/SupporterBadge.svelte';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { Route } from '#lib/route.ts';
  import { hideBackupsReminder } from '#lib/stores/preferences.store.ts';
  import { ImmichBackupsSidebarItem } from '@futo-org/backups-orchestrator-ui';
  import PurchaseInfo from './PurchaseInfo.svelte';
  import ServerStatus from './ServerStatus.svelte';
  import StorageSpace from './StorageSpace.svelte';
</script>

<div class="ms-4 mt-auto overflow-hidden rounded-lg">
  <StorageSpace />
  <SupporterBadge />

  {#if galleryShowsFutoBackups && authManager.user.isAdmin && !$hideBackupsReminder}
    <ImmichBackupsSidebarItem href={Route.backups()} />
  {/if}
</div>

<PurchaseInfo />

<div class="mt-2 mb-6">
  <ServerStatus />
</div>
