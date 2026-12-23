<script lang="ts">
  import ReadOnlyDemoNotice from '#lib/components/admin/ReadOnlyDemoNotice.svelte';
  import AdminPageLayout from '#lib/components/layouts/AdminPageLayout.svelte';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { createPreloadedQuery } from '#lib/queries/client.ts';
  import { getQueuesQuery } from '#lib/queries/queue.query.ts';
  import { getQueuesActions } from '#lib/services/queue.service.ts';
  import { CommandPaletteDefaultProvider, Container, type ActionItem } from '@immich/ui';
  import { t } from 'svelte-i18n';
  import type { PageData } from './$types';
  import QueuePanel from './QueuePanel.svelte';

  type Props = {
    data: PageData;
  };

  const { data }: Props = $props();

  const query = createPreloadedQuery(getQueuesQuery);
  const queues = $derived(query.data);

  const { ResumePaused, CreateJob, ManageConcurrency } = $derived(getQueuesActions($t, queues));
  const isReadOnlyDemo = $derived(authManager.isReadOnlyDemo);
  const commands: ActionItem[] = $derived([CreateJob, ManageConcurrency]);
  const pageActions = $derived(isReadOnlyDemo ? [ManageConcurrency] : [ResumePaused, CreateJob, ManageConcurrency]);
</script>

<CommandPaletteDefaultProvider name={$t('admin.queues')} actions={commands} />

<AdminPageLayout breadcrumbs={[{ title: data.meta.title }]} actions={pageActions}>
  <Container size="medium" center>
    <ReadOnlyDemoNotice />
    <QueuePanel {queues} />
  </Container>
</AdminPageLayout>
