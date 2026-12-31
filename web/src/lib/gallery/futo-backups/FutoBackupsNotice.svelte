<script lang="ts">
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { getFutoBackupsStatus } from '@immich/sdk';
  import { modalManager } from '@immich/ui';
  import FutoBackupsNoticeModal from './FutoBackupsNoticeModal.svelte';

  // Tells an admin once per browser that the FUTO backups set up on an earlier release no longer run.
  const DISMISSED_KEY = 'futo-backups-notice-dismissed';

  const isAdmin = $derived(authManager.authenticated && authManager.user.isAdmin);
  let checked = false;

  const showNotice = async () => {
    try {
      const { wasUsed } = await getFutoBackupsStatus();
      if (!wasUsed) {
        return;
      }
      await modalManager.show(FutoBackupsNoticeModal, {});
      localStorage.setItem(DISMISSED_KEY, 'true');
    } catch (error) {
      // an older server has no such endpoint, and maintenance mode does not answer it
      console.warn('Could not check for FUTO Backups:', error);
    }
  };

  $effect(() => {
    if (!isAdmin || checked || localStorage.getItem(DISMISSED_KEY)) {
      return;
    }
    checked = true;
    void showNotice();
  });
</script>
