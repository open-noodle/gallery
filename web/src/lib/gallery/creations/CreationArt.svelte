<script lang="ts">
  import { drawCreation, loadPhoto, type Recipe } from '#lib/gallery/creations/creation-draw.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { AssetMediaSize } from '@immich/sdk';
  import { t } from 'svelte-i18n';

  type Props = {
    recipe: Recipe;
    /** Pixels it is drawn with; the page scales it. */
    width?: number;
    label: string;
    class?: string;
  };

  let { recipe, width = 900, label, class: className = '' }: Props = $props();

  let canvas = $state<HTMLCanvasElement>();
  let isDrawn = $state(false);

  $effect(() => {
    const [target, wanted] = [canvas, recipe];
    if (!target) {
      return;
    }
    // A recipe that changed meanwhile draws itself; this one is not shown anymore.
    let isCurrent = true;
    Promise.all(wanted.photos.map((photo) => loadPhoto(photo, AssetMediaSize.Preview)))
      .then((images) => {
        if (isCurrent) {
          drawCreation(target, wanted, images, { width, font: getComputedStyle(target).fontFamily || 'sans-serif' });
          isDrawn = true;
        }
      })
      .catch((error) => isCurrent && handleError(error, $t('errors.failed_to_load_assets')));
    return () => (isCurrent = false);
  });
</script>

<canvas
  bind:this={canvas}
  class="{className} transition-opacity {isDrawn ? '' : 'opacity-0'}"
  data-testid="creation-art"
>
  {label}
</canvas>
