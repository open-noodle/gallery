<script lang="ts">
  import PersonRuleMatches from '#lib/gallery/spaces/person-auto-add/PersonRuleMatches.svelte';
  import ProfilePicker from '#lib/gallery/spaces/person-auto-add/ProfilePicker.svelte';
  import {
    deleteRuleMutation,
    pauseRuleMutation,
    setRuleMutation,
    type RuleScope,
  } from '#lib/gallery/spaces/person-auto-add/rule.query.ts';
  import { queryClient } from '#lib/queries/client.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { createDateFormatter, createUrl } from '#lib/utils.ts';
  import {
    SpacePersonActiveState,
    SpacePersonMode,
    SpacePersonState,
    getPeopleThumbnailPath,
    type SpacePersonProfileDto,
    type SpacePersonRuleDto,
  } from '@immich/sdk';
  import { Button } from '@immich/ui';
  import { createMutation } from '@tanstack/svelte-query';
  import { t } from 'svelte-i18n';

  interface Props {
    scope: RuleScope;
    spaceName: string;
    hiddenFromMyTimeline: boolean;
    rule: SpacePersonRuleDto;
    recognitionEnabled: boolean;
  }

  let { scope, spaceName, hiddenFromMyTimeline, rule, recognitionEnabled }: Props = $props();

  const save = createMutation(
    () => setRuleMutation(scope),
    () => queryClient,
  );
  const pause = createMutation(
    () => pauseRuleMutation(scope),
    () => queryClient,
  );
  const remove = createMutation(
    () => deleteRuleMutation(scope),
    () => queryClient,
  );
  const busy = $derived(save.isPending || pause.isPending || remove.isPending);
  const needsProfile = $derived(!rule.profile);
  let editing = $state(false);
  let picking = $state(false);
  let confirmation = $state<'automatic' | 'delete'>();
  let profile = $state<SpacePersonProfileDto | null>(rule.profile);
  let includeExisting = $state(false);
  const configuring = $derived(editing || needsProfile);
  const warning = $derived($t('space_auto_add_warning', { values: { name: spaceName } }));

  const cancel = () => {
    profile = rule.profile;
    includeExisting = false;
    editing = false;
    picking = false;
  };

  const activate = (resume = false) => {
    if (!profile || busy || !recognitionEnabled) {
      return;
    }
    const spacePersonRuleSetDto = {
      expectedRevision: rule.revision,
      personGroupId: profile.personGroupId,
      mode: resume ? rule.mode : SpacePersonMode.Automatic,
      ...(rule.supportsIncludeExisting && { includeExisting: !resume && includeExisting }),
      state: SpacePersonActiveState.Active,
    } as const;

    save.mutate([{ spaceId: scope.spaceId, spacePersonRuleSetDto }], { onSuccess: cancel });
  };

  const confirm = (approved: boolean) => {
    if (approved && confirmation === 'automatic') {
      activate(true);
    } else if (approved && confirmation === 'delete' && rule.revision) {
      remove.mutate([{ spaceId: scope.spaceId, spacePersonRuleRevisionDto: { expectedRevision: rule.revision } }]);
    }
    confirmation = undefined;
  };
</script>

{#if confirmation}
  <div class="flex flex-col gap-3" role="alert">
    <h3 class="font-medium">{$t(confirmation === 'delete' ? 'space_auto_add_delete' : 'space_auto_add_automatic')}</h3>
    <p>{confirmation === 'delete' ? $t('space_auto_add_pause_hint') : warning}</p>
    <div class="flex flex-wrap justify-end gap-2">
      <Button color="secondary" onclick={() => confirm(false)}>{$t('cancel')}</Button>
      <Button
        color={confirmation === 'delete' ? 'danger' : 'primary'}
        disabled={confirmation === 'automatic' && !recognitionEnabled}
        onclick={() => confirm(true)}
      >
        {$t('confirm')}
      </Button>
    </div>
  </div>
{:else}
  {#if !recognitionEnabled}
    <p class="rounded-xl bg-subtle p-3 text-sm">{$t('space_auto_add_disabled')}</p>
  {/if}

  {#if rule.state === SpacePersonState.NeedsSelection}
    <p role="status">{$t('space_auto_add_missing')}</p>
  {/if}

  {#if profile && !picking}
    <div class="flex items-center gap-3">
      <img
        class="size-14 rounded-full object-cover"
        alt=""
        src={createUrl(getPeopleThumbnailPath(profile.personGroupId))}
      />
      <div class="min-w-0 flex-1">
        <p class="truncate font-medium">{profile.name || $t('unknown')}</p>
        {#if !configuring}
          <p class="text-sm">
            {$t(rule.state === SpacePersonState.Active ? 'enabled' : 'paused')}
            {#if rule.mode === SpacePersonMode.Review}
              · {$t('space_auto_add_review')}
            {/if}
          </p>
          {#if rule.enabledAt}
            <time class="text-xs" datetime={rule.enabledAt}>
              {createDateFormatter($locale).formatDateTime(new Date(rule.enabledAt))}
            </time>
          {/if}
        {/if}
      </div>
      <Button
        size="small"
        variant="ghost"
        disabled={busy || !!rule.existingRemaining}
        onclick={() => (configuring ? (picking = true) : (editing = true))}
      >
        {$t(configuring ? 'change' : 'edit')}
      </Button>
    </div>
  {/if}

  {#if configuring}
    {#if !profile || picking}
      <ProfilePicker
        {scope}
        revision={rule.revision}
        onPick={(person) => {
          profile = person;
          includeExisting = false;
          picking = false;
        }}
      />
    {/if}
    {#if profile && !picking}
      {#if rule.supportsIncludeExisting}
        <fieldset class="flex flex-col gap-2" disabled={busy || !recognitionEnabled}>
          <legend class="mb-2 text-sm font-medium">{$t('space_auto_add_hint')}</legend>
          {#each [false, true] as all (all)}
            <label
              class="flex min-h-12 cursor-pointer items-center gap-3 rounded-xl border border-current/20 px-4 py-3 has-checked:border-primary has-checked:bg-primary/5 has-disabled:cursor-default has-disabled:opacity-60"
            >
              <input
                type="radio"
                name="includeExisting"
                class="size-4 shrink-0 accent-primary"
                bind:group={includeExisting}
                value={all}
                aria-label={$t(all ? 'space_auto_add_all' : 'space_auto_add_new')}
              />
              <span class="flex flex-col gap-0.5">
                <span class="font-medium">{$t(all ? 'space_auto_add_all' : 'space_auto_add_new')}</span>
                <span class="text-sm text-muted">
                  {$t(all ? 'space_auto_add_all_hint' : 'space_auto_add_new_hint')}
                </span>
              </span>
            </label>
          {/each}
        </fieldset>
      {:else}
        <p>{$t('space_auto_add_new_hint')}</p>
      {/if}
      <p class="text-sm">{warning}</p>
    {/if}
    <div class="flex flex-wrap justify-end gap-2">
      {#if editing || picking}
        <Button color="secondary" disabled={busy} onclick={cancel}>{$t('cancel')}</Button>
      {/if}
      {#if profile && !picking}
        <Button disabled={busy || !recognitionEnabled} onclick={() => activate()}>
          {$t(rule.state === SpacePersonState.Active ? 'save' : 'enable')}
        </Button>
      {/if}
    </div>
  {/if}

  {#if rule.revision && !editing}
    {const revision = rule.revision}
    <div class="flex flex-wrap items-center justify-between gap-2">
      <Button variant="ghost" color="danger" size="small" disabled={busy} onclick={() => (confirmation = 'delete')}>
        {$t('space_auto_add_delete')}
      </Button>
      {#if rule.state === SpacePersonState.Active}
        <Button
          color="secondary"
          disabled={busy}
          onclick={() =>
            pause.mutate([{ spaceId: scope.spaceId, spacePersonRuleRevisionDto: { expectedRevision: revision } }])}
        >
          {$t('pause')}
        </Button>
      {:else if rule.state === SpacePersonState.Paused}
        <Button
          disabled={busy || !recognitionEnabled}
          onclick={() => {
            if (rule.mode === SpacePersonMode.Automatic) {
              confirmation = 'automatic';
            } else {
              activate(true);
            }
          }}
        >
          {$t('resume')}
        </Button>
      {/if}
    </div>
    <p class="text-sm">{$t('space_auto_add_pause_hint')}</p>
    {#if rule.existingRemaining}
      <p role="status" class="rounded-xl bg-subtle p-3 text-sm">
        {$t('space_auto_add_remaining', { values: { count: rule.existingRemaining } })}
      </p>
    {/if}
    {#if rule.state === SpacePersonState.Active && rule.mode === SpacePersonMode.Review}
      <PersonRuleMatches {scope} {revision} {hiddenFromMyTimeline} pendingCount={rule.pendingCount} />
    {/if}
  {/if}
{/if}
