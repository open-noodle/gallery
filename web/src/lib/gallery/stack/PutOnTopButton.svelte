<script lang="ts">
  import { getStackActions } from '#lib/services/stack.service.ts';
  import type { AssetResponseDto, StackResponseDto } from '@immich/sdk';
  import { ActionButton } from '@immich/ui';
  import { t } from 'svelte-i18n';

  interface Props {
    /** The whole stack, also where the strip shows only an album's part of it. */
    stack: StackResponseDto | undefined;
    /** The photo that is open, not one the pointer only passes over in the strip. */
    asset: AssetResponseDto;
  }

  const { stack, asset }: Props = $props();
  const { SetPrimaryAsset } = $derived(getStackActions($t, stack, asset));
</script>

<!-- The menu's own action, beside the viewer's stack strip: it shows nothing where the menu does not offer it. -->
<div class="dark shrink-0 px-1 empty:hidden sm:px-0 sm:pb-3">
  <ActionButton action={SetPrimaryAsset} type="button" variant="filled" color="secondary" shape="round" />
</div>
