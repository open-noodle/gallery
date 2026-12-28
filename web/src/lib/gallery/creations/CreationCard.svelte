<script lang="ts">
  import { CreateRoute } from '#lib/gallery/create/create-route.ts';
  import CreationArt from '#lib/gallery/creations/CreationArt.svelte';
  import { creationReason, creationTitle } from '#lib/gallery/creations/creation-text.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import type { CreationResponseDto } from '@immich/sdk';
  import { Icon } from '@immich/ui';
  import { mdiCreation } from '@mdi/js';
  import { t } from 'svelte-i18n';

  type Props = {
    creation: CreationResponseDto;
  };

  let { creation }: Props = $props();

  const title = $derived(creationTitle($t, creation));
  const [background] = $derived(creation.photos);
</script>

<!-- The size of a MemoryCard, which it stands next to. All of the creation shows: a collage cut off is no collage. -->
<a
  class="group relative me-2 inline-block aspect-3/4 h-54 overflow-hidden rounded-xl bg-gray-800 shadow-sm last:me-0 max-md:h-37.5 md:me-4 md:aspect-4/3 xl:aspect-video"
  href={CreateRoute.creations({ id: creation.id })}
  data-testid="creation-card"
>
  <img
    class="absolute inset-0 size-full scale-125 object-cover blur-xl brightness-75"
    src={getAssetMediaUrl({ id: background.id, cacheKey: background.thumbhash })}
    alt=""
    draggable="false"
  />
  <CreationArt
    recipe={creation}
    width={600}
    label={title}
    class="absolute inset-0 size-full object-contain p-3 drop-shadow-lg md:ps-[40%]"
  />
  <span
    class="absolute inset-0 bg-linear-to-t from-black/60 via-transparent to-transparent transition-all group-hover:bg-black/10"
  ></span>
  <Icon icon={mdiCreation} size="24" class="absolute inset-s-3 top-3 text-white drop-shadow-md" aria-hidden />
  <span class="absolute inset-s-4 inset-e-4 bottom-2 whitespace-normal text-white md:inset-e-[55%]">
    <span class="block text-lg max-md:text-sm">{title}</span>
    <span class="line-clamp-2 text-sm text-white/80 max-md:hidden">{creationReason($t, creation)}</span>
  </span>
</a>
