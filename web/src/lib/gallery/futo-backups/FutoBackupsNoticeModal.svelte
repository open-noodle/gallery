<script lang="ts">
  import { BasicModal, Link } from '@immich/ui';
  import { t } from 'svelte-i18n';

  type Props = {
    onClose: () => void;
  };

  const { onClose }: Props = $props();
</script>

<BasicModal
  size="small"
  title={$t('futo_backups_unsupported_title')}
  closeText={$t('acknowledge')}
  closeColor="primary"
  {onClose}
  icon={false}
>
  <p>{$t('futo_backups_unsupported_description')}</p>

  <ul class="mt-4 flex flex-col gap-2">
    <li><Link href="https://backups.futo.cloud/">{$t('futo_backups_unsupported_manage_subscription')}</Link></li>
    <li>
      <Link href="https://docs.opennoodle.de/install/upgrading#futo-backups-is-no-longer-included">
        {$t('futo_backups_unsupported_guide')}
      </Link>
    </li>
  </ul>
</BasicModal>
