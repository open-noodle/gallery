<script lang="ts">
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { createQuery } from '#lib/queries/client.ts';
  import { getStorageQuery } from '#lib/queries/server-info.query.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { getByteUnitString } from '#lib/utils/byte-units.ts';
  import { Icon } from '@immich/ui';
  import { mdiCloudOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  // Duplicated from StorageSpace.svelte because giving that upstream component a
  // `compact` prop would add a fifth upstream file. The derivation is mirrored line for
  // line, and rail-storage.spec.ts pins it against a table of expected byte values.
  const hasQuota = $derived(authManager.user.quotaSizeInBytes !== null);
  const showServerStorage = $derived(!hasQuota && authManager.user.isAdmin);
  const isUnlimited = $derived(!hasQuota && !authManager.user.isAdmin);

  const query = createQuery(() => ({ ...getStorageQuery(), enabled: showServerStorage }));
  const serverInfo = $derived(query.data);

  const usedBytes = $derived((showServerStorage ? serverInfo?.diskUseRaw : authManager.user.quotaUsageInBytes) ?? 0);
  const availableBytes = $derived(
    (showServerStorage ? serverInfo?.diskSizeRaw : authManager.user.quotaSizeInBytes) ?? 0,
  );

  const getUsageLabel = (maxPrecision?: number) => {
    const used = getByteUnitString(usedBytes, $locale, maxPrecision);
    if (isUnlimited) {
      return $t('storage_usage_unlimited', { values: { used } });
    }

    return $t('storage_usage', {
      values: { used, available: getByteUnitString(availableBytes, $locale, maxPrecision) },
    });
  };
</script>

<div
  data-testid="rail-storage"
  class="mt-auto mb-6 flex justify-center py-2"
  data-used={usedBytes}
  data-available={availableBytes}
  title={getUsageLabel(3)}
>
  <Icon icon={mdiCloudOutline} size="1.375em" aria-label={$t('storage')} />
</div>
