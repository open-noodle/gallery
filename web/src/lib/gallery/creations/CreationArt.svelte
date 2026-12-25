<script lang="ts">
  import { drawnPhotos, loadPhoto, showCreation, type Recipe } from '#lib/gallery/creations/creation-draw.ts';
  import { mediaQueryManager } from '#lib/stores/media-query-manager.svelte.ts';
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
    const [target, wanted, isStill] = [canvas, recipe, mediaQueryManager.reducedMotion];
    if (!target) {
      return;
    }
    // A recipe that changed meanwhile draws itself; this one is not shown anymore.
    let isCurrent = true;
    let stop = () => {};
    Promise.all(drawnPhotos(wanted).map((photo) => loadPhoto(photo, AssetMediaSize.Preview)))
      .then((images) => {
        if (isCurrent) {
          const font = getComputedStyle(target).fontFamily || 'sans-serif';
          stop = showCreation(target, wanted, images, { width, font, isStill });
          isDrawn = true;
        }
      })
      .catch((error) => isCurrent && handleError(error, $t('errors.failed_to_load_assets')));
    return () => {
      isCurrent = false;
      stop();
    };
  });
</script>

<canvas
  bind:this={canvas}
  class="{className} transition-opacity {isDrawn ? '' : 'opacity-0'}"
  data-testid="creation-art"
>
  {label}
</canvas>
