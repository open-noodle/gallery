<script lang="ts">
  import PersonRulePanel from '#lib/gallery/spaces/person-auto-add/PersonRulePanel.svelte';
  import { getRuleQuery, ruleKey, type RuleScope } from '#lib/gallery/spaces/person-auto-add/rule.query.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
  import { queryClient } from '#lib/queries/client.ts';
  import { IconButton, LoadingSpinner, Modal, ModalBody } from '@immich/ui';
  import { mdiRefresh } from '@mdi/js';
  import { createQuery } from '@tanstack/svelte-query';
  import { t } from 'svelte-i18n';

  interface Props {
    scope: RuleScope;
    spaceName: string;
    hiddenFromMyTimeline?: boolean;
    canEdit: () => boolean;
    onImport?: () => void;
    onClose: () => void;
  }

  let { scope, spaceName, hiddenFromMyTimeline = false, canEdit, onImport, onClose }: Props = $props();

  const features = $derived(featureFlagsManager.valueOrUndefined);
  const allowed = $derived(
    features?.spacePersonAutoAdd === true &&
      authManager.authenticated &&
      authManager.user.id === scope.userId &&
      canEdit(),
  );
  const rule = createQuery(
    () => ({
      ...getRuleQuery(scope),
      enabled: allowed,
    }),
    () => queryClient,
  );

  $effect(() => {
    if (!allowed) {
      onClose();
    } else if (rule.data?.existingRemaining) {
      onImport?.();
    }
  });
</script>

<Modal title={$t('space_auto_add')} {onClose} size="medium">
  <ModalBody>
    <div class="flex flex-col gap-4">
      <div class="flex items-center justify-between gap-2">
        <h2 class="truncate font-semibold">{spaceName}</h2>
        {#if rule.data?.revision || rule.isError}
          <IconButton
            icon={mdiRefresh}
            aria-label={$t('refresh')}
            size="small"
            variant="ghost"
            disabled={rule.isFetching}
            onclick={() => queryClient.invalidateQueries({ queryKey: ruleKey(scope) })}
          />
        {/if}
      </div>
      {#if allowed}
        {#if rule.isError}
          <p role="alert">{$t('errors.something_went_wrong')}</p>
        {:else if rule.data}
          {#key rule.data.revision}
            <PersonRulePanel
              {scope}
              {spaceName}
              {hiddenFromMyTimeline}
              rule={rule.data}
              recognitionEnabled={features?.facialRecognition === true}
            />
          {/key}
        {:else}
          <LoadingSpinner />
        {/if}
      {/if}
    </div>
  </ModalBody>
</Modal>
