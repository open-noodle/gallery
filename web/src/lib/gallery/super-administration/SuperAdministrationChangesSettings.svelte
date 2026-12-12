<script lang="ts">
  import SettingAccordion from '#lib/components/shared-components/settings/SettingAccordion.svelte';
  import SuperAdministrationActivity from '#lib/gallery/super-administration/SuperAdministrationActivity.svelte';
  import { SUPER_ADMINISTRATION_CHANGES_KEY } from '#lib/gallery/super-administration/changes-link.ts';
  import { mdiShieldAccountOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  // Account settings: what super-administrators changed on this account's own photos, albums and Spaces. Every account
  // sees it, so owners can check any change made to their items. Rendered with one line by UserSettingsList.
</script>

<SettingAccordion
  icon={mdiShieldAccountOutline}
  key={SUPER_ADMINISTRATION_CHANGES_KEY}
  title={$t('super_administration.changes_title')}
  subtitle={$t('super_administration.changes_subtitle')}
>
  <SuperAdministrationActivity scope="owner" />
</SettingAccordion>
