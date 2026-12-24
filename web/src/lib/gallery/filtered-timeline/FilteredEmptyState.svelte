<script lang="ts">
  import { Button, Icon } from '@immich/ui';
  import { mdiImageOffOutline } from '@mdi/js';

  interface Props {
    /** What is missing, e.g. "No results". */
    message: string;
    /** Tells what to do about it. Left out when there is nothing to do. */
    description?: string;
    /** The button's label; the button shows only with `onClear`. */
    clearLabel?: string;
    onClear?: () => void;
  }

  let { message, description, clearLabel, onClear }: Props = $props();
</script>

<!-- The type sizes of EmptyPlaceholder (title text-xl font-medium, text font-light), a smaller icon, a small button. -->
<div
  class="flex min-h-[calc(66vh-11rem)] w-full place-content-center items-center px-4 dark:text-white"
  data-testid="empty-state-message"
>
  <div class="flex flex-col items-center text-center">
    <Icon icon={mdiImageOffOutline} size="2.25em" />
    <p class="mt-4 text-xl font-medium">{message}</p>
    {#if description}
      <p class="mt-1 font-light">{description}</p>
    {/if}
    {#if onClear}
      <Button class="mt-4" size="small" shape="round" onclick={onClear} data-testid="empty-state-clear">
        {clearLabel}
      </Button>
    {/if}
  </div>
</div>
