<script lang="ts">
  import { CreateRoute } from '#lib/gallery/create/create-route.ts';
  import CreationArt from '#lib/gallery/creations/CreationArt.svelte';
  import { renderCreation } from '#lib/gallery/creations/creation-draw.ts';
  import { creationReason, creationTitle, ruleName } from '#lib/gallery/creations/creation-text.ts';
  import { updateCreationMutation, updateCreationRuleMutation } from '#lib/gallery/creations/creation.query.ts';
  import { createMutation } from '#lib/queries/client.ts';
  import { Route } from '#lib/route.ts';
  import { fileUploadHandler } from '#lib/utils/file-uploader.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { CreationAnswer, CreationMake, createStack, getAssetInfo, type CreationResponseDto } from '@immich/sdk';
  import { Button, toastManager } from '@immich/ui';
  import { t } from 'svelte-i18n';

  type Props = {
    creation: CreationResponseDto;
    /** It is answered and can go. */
    onDone: () => void;
  };

  let { creation, onDone }: Props = $props();

  const answer = createMutation(updateCreationMutation);
  const updateRule = createMutation(updateCreationRuleMutation);

  let element = $state<HTMLElement>();
  let isSaving = $state(false);
  let isDismissed = $state(false);
  let savedId = $state<string>();
  let isStacked = $state(false);

  const title = $derived(creationTitle($t, creation));
  const { id, rule } = $derived(creation);
  /** The film maker, where everything can still be changed. The suggestion is answered once the film is sent. */
  const filmRoute = $derived(
    CreateRoute.film({ ids: creation.photos.map(({ id }) => id), title: creation.place ?? undefined, creationId: id }),
  );

  /** The original stays on top, so the timeline does not change. A stack it is already in is kept whole. */
  const stackWithOriginal = async (originalId: string, copyId: string) => {
    const { stack } = await getAssetInfo({ id: originalId });
    const assetIds = [...new Set([stack?.primaryAssetId ?? originalId, originalId, copyId])];
    await createStack({ stackCreateDto: { assetIds } });
  };

  const save = async () => {
    isSaving = true;
    try {
      const file = await renderCreation(creation, getComputedStyle(element!).fontFamily || 'sans-serif');
      // The uploader shows its own errors.
      const [assetId] = await fileUploadHandler({ files: [file] });
      if (assetId) {
        savedId = assetId;
        await answer.mutateAsync([{ id, creationUpdateDto: { status: CreationAnswer.Saved, assetId } }]);
        if (creation.photos.length === 1) {
          await stackWithOriginal(creation.photos[0].id, assetId);
          isStacked = true;
        }
      }
    } catch (error) {
      handleError(error, $t('creation_save_failed'));
    } finally {
      isSaving = false;
    }
  };

  const dismiss = () =>
    answer.mutate([{ id, creationUpdateDto: { status: CreationAnswer.Dismissed } }], {
      onSuccess: () => {
        if (rule) {
          isDismissed = true;
        } else {
          onDone();
        }
      },
    });

  const turnOff = (rule: NonNullable<CreationResponseDto['rule']>) =>
    updateRule.mutate([{ id: rule.id, creationRuleUpdateDto: { isEnabled: false } }], {
      onSuccess: () => {
        toastManager.primary($t('creation_rule_off', { values: { name: ruleName($t, rule) } }));
        onDone();
      },
    });
</script>

<article
  bind:this={element}
  {id}
  class="flex w-full max-w-md scroll-mt-4 flex-col gap-3"
  aria-label={title}
  data-testid="creation"
>
  <div class="relative aspect-square rounded-2xl bg-gray-100 dark:bg-gray-800">
    <CreationArt recipe={creation} label={title} class="absolute inset-0 size-full object-contain p-4 drop-shadow-lg" />
  </div>
  <div>
    <h2 class="text-lg font-medium">{title}</h2>
    <p class="text-sm text-gray-600 dark:text-gray-300">{creationReason($t, creation)}</p>
  </div>
  <div class="flex flex-wrap items-center gap-2" aria-live="polite">
    {#if savedId}
      <p class="text-sm">
        {$t(isStacked ? 'creation_saved_stacked' : 'creation_saved')}
        <a class="ms-1 font-medium text-primary underline" href={Route.viewAsset({ id: savedId })}>
          {$t('collage_view')}
        </a>
      </p>
    {:else if isDismissed && rule}
      <p class="w-full text-sm">{$t('creation_not_for_me_question')}</p>
      <Button
        shape="round"
        size="small"
        color="secondary"
        disabled={updateRule.isPending}
        onclick={() => turnOff(rule)}
      >
        {$t('creation_turn_rule_off')}
      </Button>
      <Button shape="round" size="small" variant="ghost" color="secondary" onclick={onDone}>
        {$t('creation_just_this')}
      </Button>
    {:else}
      {#if creation.make === CreationMake.Film}
        <Button shape="round" size="small" href={filmRoute}>{$t('create_film')}</Button>
      {:else}
        <Button shape="round" size="small" loading={isSaving} onclick={save}>{$t('save')}</Button>
      {/if}
      <Button
        shape="round"
        size="small"
        variant="ghost"
        color="secondary"
        disabled={isSaving || answer.isPending}
        onclick={dismiss}
      >
        {$t('creation_not_for_me')}
      </Button>
    {/if}
  </div>
</article>
