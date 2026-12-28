<script lang="ts">
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import { CreateRoute } from '#lib/gallery/create/create-route.ts';
  import RuleModal from '#lib/gallery/creations/RuleModal.svelte';
  import { ruleName, ruleText } from '#lib/gallery/creations/creation-text.ts';
  import {
    creationRulesQuery,
    deleteCreationRuleMutation,
    updateCreationRuleMutation,
  } from '#lib/gallery/creations/creation.query.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { createMutation, createQuery } from '#lib/queries/client.ts';
  import type { CreationRuleResponseDto } from '@immich/sdk';
  import { Alert, Button, IconButton, LoadingSpinner, Switch, modalManager } from '@immich/ui';
  import { mdiArrowLeft, mdiPencilOutline, mdiPlus, mdiTrashCanOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    title: string;
  };

  let { title }: Props = $props();

  const rules = createQuery(creationRulesQuery);
  const updateRule = createMutation(updateCreationRuleMutation);
  const deleteRule = createMutation(deleteCreationRuleMutation);

  const own = $derived(rules.data?.filter(({ fixedKey }) => !fixedKey) ?? []);
  const fixed = $derived(rules.data?.filter(({ fixedKey }) => fixedKey) ?? []);

  const remove = async (rule: CreationRuleResponseDto) => {
    const prompt = $t('creation_rule_delete_confirm', { values: { name: rule.name } });
    if (await modalManager.showDialog({ prompt, confirmText: $t('delete') })) {
      deleteRule.mutate([{ id: rule.id }]);
    }
  };
</script>

{#snippet list(heading: string, items: CreationRuleResponseDto[])}
  <section aria-label={heading}>
    <h2 class="mb-2 text-lg font-medium">{heading}</h2>
    <ul class="divide-y divide-gray-200 dark:divide-gray-700">
      {#each items as rule (rule.id)}
        {const name = $derived(ruleName($t, rule))}
        <li class="flex items-center gap-2 py-3">
          <div class="min-w-0 grow">
            <p class="font-medium wrap-break-word">{name}</p>
            <p class="text-sm text-gray-600 dark:text-gray-300">{ruleText($t, rule)}</p>
          </div>
          {#if !rule.fixedKey}
            <IconButton
              icon={mdiPencilOutline}
              aria-label={$t('edit')}
              class="shrink-0"
              shape="round"
              variant="ghost"
              color="secondary"
              onclick={() => modalManager.show(RuleModal, { rule })}
            />
            <IconButton
              icon={mdiTrashCanOutline}
              aria-label={$t('delete')}
              class="shrink-0"
              shape="round"
              variant="ghost"
              color="secondary"
              onclick={() => remove(rule)}
            />
          {/if}
          <Switch
            aria-label={name}
            bind:checked={
              () => rule.isEnabled,
              (isEnabled) => updateRule.mutate([{ id: rule.id, creationRuleUpdateDto: { isEnabled } }])
            }
          />
        </li>
      {/each}
    </ul>
  </section>
{/snippet}

<UserPageLayout {title}>
  {#snippet leading()}
    <IconButton
      href={CreateRoute.creations()}
      icon={mdiArrowLeft}
      aria-label={$t('back')}
      shape="round"
      variant="ghost"
      color="secondary"
    />
  {/snippet}
  {#snippet buttons()}
    <Button shape="round" size="small" leadingIcon={mdiPlus} onclick={() => modalManager.show(RuleModal, {})}>
      {$t('creation_rule_new')}
    </Button>
  {/snippet}

  <div class="mx-auto flex max-w-3xl flex-col gap-8 p-2 sm:p-4">
    <p class="text-sm text-gray-600 dark:text-gray-300">{$t('creation_rules_hint')}</p>
    {#if !authManager.preferences.memories.enabled}
      <Alert color="warning" title={$t('creation_rules_off')} />
    {/if}
    {#if rules.isPending}
      <div class="flex justify-center py-24"><LoadingSpinner /></div>
    {:else}
      {#if own.length > 0}
        {@render list($t('creation_rules_own'), own)}
      {/if}
      {@render list($t('creation_rules_fixed'), fixed)}
    {/if}
  </div>
</UserPageLayout>
