<script lang="ts">
  import Callout from '#lib/gallery/storage-migration/Callout.svelte';
  import SectionCard from '#lib/gallery/storage-migration/SectionCard.svelte';
  import { isRefusal } from '#lib/gallery/storage-migration/storage-migration.ts';
  import { getServerErrorMessage } from '#lib/utils/handle-error.ts';
  import { Button, Icon } from '@immich/ui';
  import { mdiChevronDown, mdiUndoVariant } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    rollingBack?: boolean;
    /** Something else is going on that a rollback would get in the way of. */
    disabled?: boolean;
    /** The server has no migration with the batch ID. */
    isUnknown?: boolean;
    error?: unknown;
    onRollback: (batchId: string) => void;
  };

  const { rollingBack = false, disabled = false, isUnknown = false, error, onRollback }: Props = $props();

  const id = $props.id();

  let isOpen = $state(false);
  let batchId = $state('');

  const handleSubmit = (event: SubmitEvent) => {
    event.preventDefault();
    onRollback(batchId.trim());
  };
</script>

<SectionCard>
  <div>
    <h2>
      <button
        type="button"
        class="flex min-h-17 w-full cursor-pointer items-center gap-3 px-6 py-3 text-start font-sans tracking-normal"
        aria-expanded={isOpen}
        aria-controls={id}
        onclick={() => (isOpen = !isOpen)}
      >
        <span class="flex min-w-0 flex-1 flex-col gap-0.5">
          <span class="text-[15px]/[22px] font-semibold">{$t('admin.storage_migration_roll_back')}</span>
          <span class="text-[13px]/[19px] font-normal text-pretty text-muted">
            {$t('admin.storage_migration_roll_back_description')}
          </span>
        </span>
        <Icon icon={mdiChevronDown} size="22" flopped={isOpen} class="flex-none text-muted" aria-hidden />
      </button>
    </h2>

    <div {id}>
      {#if isOpen}
        <form class="flex flex-col gap-4 px-6 pt-1 pb-6" onsubmit={handleSubmit}>
          <Callout color="warning" title={$t('admin.storage_migration_roll_back_warning')}>
            {$t('admin.storage_migration_roll_back_warning_description')}
          </Callout>
          <div class="flex flex-wrap items-end gap-x-3 gap-y-2.5">
            <label class="flex min-w-0 flex-[1_1_320px] flex-col gap-1.5 text-[13px]/[19px] font-medium text-muted">
              {$t('admin.storage_migration_batch_id')}
              <input
                type="text"
                bind:value={batchId}
                autocomplete="off"
                spellcheck="false"
                aria-describedby="{id}-hint"
                class="h-11 rounded-lg bg-gray-100 px-3.5 font-mono text-sm font-normal text-dark ring-1 ring-gray-200 outline-none ring-inset focus:ring-primary dark:bg-gray-800 dark:ring-gray-700 dark:focus:ring-primary"
              />
            </label>
            <Button
              type="submit"
              color="secondary"
              variant="outline"
              leadingIcon={mdiUndoVariant}
              loading={rollingBack}
              disabled={disabled || !batchId.trim()}
            >
              {$t('admin.storage_migration_roll_back_action')}
            </Button>
          </div>
          <p id="{id}-hint" class="text-[13px]/[19px] text-pretty text-muted">
            {$t('admin.storage_migration_roll_back_hint')}
          </p>
          {#if isUnknown}
            <Callout color="warning" title={$t('admin.storage_migration_roll_back_unknown')} isAnswer>
              {$t('admin.storage_migration_roll_back_unknown_description')}
            </Callout>
          {:else if isRefusal(error)}
            <Callout
              color="danger"
              title={$t('admin.storage_migration_roll_back_refused')}
              serverMessage={getServerErrorMessage(error)}
              isAnswer
            />
          {:else if error}
            <Callout
              color="danger"
              title={$t('admin.storage_migration_roll_back_unconfirmed')}
              serverMessage={getServerErrorMessage(error) ?? String(error)}
              isAnswer
            >
              {$t('admin.storage_migration_roll_back_unconfirmed_description')}
            </Callout>
          {/if}
        </form>
      {/if}
    </div>
  </div>
</SectionCard>
