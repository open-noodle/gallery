<script lang="ts">
  import PersonRuleModal from '#lib/gallery/spaces/person-auto-add/PersonRuleModal.svelte';
  import { getRuleQuery, type RuleScope } from '#lib/gallery/spaces/person-auto-add/rule.query.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { eventManager } from '#lib/managers/event-manager.svelte.ts';
  import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
  import { queryClient } from '#lib/queries/client.ts';
  import { Button, modalManager } from '@immich/ui';
  import { mdiAccountArrowRightOutline } from '@mdi/js';
  import { QueryObserver } from '@tanstack/svelte-query';
  import { t } from 'svelte-i18n';

  interface Props {
    spaceId: string;
    spaceName: string;
    hiddenFromMyTimeline?: boolean;
    canEdit: () => boolean;
  }

  let { spaceId, spaceName, hiddenFromMyTimeline = false, canEdit }: Props = $props();
  let importing = $state.raw<RuleScope>();

  $effect(() => {
    const scope = importing;
    if (!scope) {
      return;
    }
    if (
      scope.spaceId !== spaceId ||
      !canEdit() ||
      !authManager.authenticated ||
      scope.userId !== authManager.user.id ||
      !featureFlagsManager.valueOrUndefined?.spacePersonAutoAdd
    ) {
      importing = undefined;
      return;
    }
    const observer = new QueryObserver(queryClient, { ...getRuleQuery(scope), refetchInterval: 3000 });
    return observer.subscribe(({ data, isSuccess, isFetching }) => {
      if (isSuccess && !isFetching && !data.existingRemaining) {
        importing = undefined;
        eventManager.emit('SpaceAddAssets', { spaceId: scope.spaceId, assetIds: [], hiddenFromMyTimeline });
      }
    });
  });

  const open = () => {
    const scope = { userId: authManager.user.id, spaceId };
    return modalManager.show(PersonRuleModal, {
      scope,
      spaceName,
      hiddenFromMyTimeline,
      canEdit: () => spaceId === scope.spaceId && canEdit(),
      onImport: () => (importing = scope),
    });
  };
</script>

{#if featureFlagsManager.valueOrUndefined?.spacePersonAutoAdd === true && canEdit()}
  <Button
    size="small"
    variant="ghost"
    leadingIcon={mdiAccountArrowRightOutline}
    aria-label={$t('space_auto_add')}
    title={$t('space_auto_add')}
    onclick={open}
  >
    <span class="hidden md:inline">{$t('space_auto_add')}</span>
  </Button>
{/if}
