<script lang="ts">
  import type { Platform } from '#lib/utils/open-in-app.ts';
  import { appStoreBadge, playStoreBadge } from '@immich/ui';
  import { STORES, trackStoreOpened } from './app-events.ts';

  interface Props {
    platform: Platform;
    from: 'popup' | 'qr' | 'link';
    class?: string;
  }

  let { platform, from, class: className = 'h-11' }: Props = $props();
</script>

<a href={STORES[platform].url} target="_blank" rel="noreferrer" onclick={() => void trackStoreOpened(platform, from)}>
  <img
    src={platform === 'ios' ? appStoreBadge : playStoreBadge}
    alt={STORES[platform].name}
    class={['w-auto', className]}
  />
</a>
