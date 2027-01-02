<script lang="ts">
  import { Alert } from '@immich/ui';
  import { mdiAlertOutline, mdiInformationVariantCircleOutline } from '@mdi/js';
  import { tick, type Snippet } from 'svelte';

  type Props = {
    color: 'danger' | 'warning' | 'primary';
    title: string;
    /** What the server said, word for word. */
    serverMessage?: string;
    /** It answers a button that can be far away on the page, so it comes into view when it appears. */
    isAnswer?: boolean;
    /** A button for what can be done about it. */
    action?: Snippet;
    children?: Snippet;
  };

  const { color, title, serverMessage, isAnswer = false, action, children }: Props = $props();

  // not before the alert has filled itself, which takes it one more update
  const scrollIntoView = (element: HTMLElement) => void tick().then(() => element.scrollIntoView({ block: 'nearest' }));
</script>

<div role={color === 'danger' ? 'alert' : 'status'} class="scroll-my-6" {@attach isAnswer && scrollIntoView}>
  <Alert
    {color}
    {title}
    size="medium"
    icon={color === 'primary' ? mdiInformationVariantCircleOutline : mdiAlertOutline}
    class="rounded-xl shadow-none"
  >
    {#if children}
      <p class="text-sm/[21px] text-pretty">{@render children()}</p>
    {/if}
    {#if serverMessage}
      <p class="font-mono text-[13px]/5 wrap-anywhere">{serverMessage}</p>
    {/if}
    {#if action}
      <div class="mt-1">{@render action()}</div>
    {/if}
  </Alert>
</div>
