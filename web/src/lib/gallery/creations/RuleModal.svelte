<script lang="ts">
  import PeoplePickerModal from '#lib/gallery/asset-viewer/PeoplePickerModal.svelte';
  import CreationArt from '#lib/gallery/creations/CreationArt.svelte';
  import { makesFor } from '#lib/gallery/creations/creation-design.ts';
  import { lookText, makeText, oftenText, whenText } from '#lib/gallery/creations/creation-text.ts';
  import {
    createCreationRuleMutation,
    creationPreviewQuery,
    updateCreationRuleMutation,
  } from '#lib/gallery/creations/creation.query.ts';
  import { createMutation, createQuery } from '#lib/queries/client.ts';
  import { getPersonQuery } from '#lib/queries/person.query.ts';
  import { getPeopleThumbnailUrl } from '#lib/utils.ts';
  import {
    CreationLook,
    CreationMake,
    CreationOften,
    CreationWhen,
    type CreationRecipeDto,
    type CreationRuleResponseDto,
  } from '@immich/sdk';
  import { Button, Field, FormModal, Input, LoadingSpinner, Select, modalManager } from '@immich/ui';
  import { mdiAccountOutline } from '@mdi/js';
  import { untrack } from 'svelte';
  import { t } from 'svelte-i18n';

  type Props = {
    /** The rule to change; without it, a new one. */
    rule?: CreationRuleResponseDto;
    onClose: () => void;
  };

  let { rule, onClose }: Props = $props();

  const initial = untrack(() => rule);
  let name = $state(initial?.name ?? '');
  let when = $state(initial?.when ?? CreationWhen.Pet);
  let make = $state(initial?.make ?? CreationMake.Collage);
  let look = $state(initial?.look ?? CreationLook.None);
  let often = $state(initial?.often ?? CreationOften.Week);
  let words = $state(initial?.words ?? '');
  let personId = $state(initial?.personId ?? undefined);

  const createRule = createMutation(createCreationRuleMutation);
  const updateRule = createMutation(updateCreationRuleMutation);

  const person = createQuery(() => ({
    ...getPersonQuery(personId ?? ''),
    enabled: when === CreationWhen.Person && !!personId,
  }));

  const recipe: CreationRecipeDto = $derived({
    when,
    make,
    // A film shows its photos as they are.
    look: make === CreationMake.Film ? CreationLook.None : look,
    personId: when === CreationWhen.Person ? personId : undefined,
    words: when === CreationWhen.Words ? words.trim() : undefined,
  });
  const isComplete = $derived(
    (when !== CreationWhen.Person || !!personId) && (when !== CreationWhen.Words || !!words.trim()),
  );
  // Left empty, a rule is called what it waits for.
  const finalName = $derived(name.trim() || (recipe.words ?? person.data?.name) || whenText($t, when));

  // The words are looked up once the typing pauses, not letter by letter. The look changes only the drawing.
  let lookedUp = $state.raw<CreationRecipeDto>();
  $effect(() => {
    const next = isComplete ? { ...recipe, look: CreationLook.None } : undefined;
    const timer = setTimeout(() => (lookedUp = next), when === CreationWhen.Words ? 600 : 0);
    return () => clearTimeout(timer);
  });
  const preview = createQuery(() => ({
    ...creationPreviewQuery(lookedUp ?? recipe),
    enabled: !!lookedUp,
    staleTime: 60_000,
  }));
  const found = $derived(isComplete && lookedUp?.make === make && lookedUp.when === when ? preview.data : undefined);

  const optionsOf = <T extends string>(values: T[], label: (value: T) => string) =>
    values.map((value) => ({ value, label: label(value) }));

  const onWhen = (value: CreationWhen) => {
    when = value;
    if (!makesFor(value).includes(make)) {
      make = CreationMake.Collage;
    }
  };

  const choosePerson = async () => {
    const people = await modalManager.show(PeoplePickerModal, {});
    personId = people?.[0]?.id ?? personId;
  };

  const onSubmit = async () => {
    const dto = { ...recipe, name: finalName.slice(0, 60), often };
    try {
      await (rule
        ? updateRule.mutateAsync([{ id: rule.id, creationRuleUpdateDto: dto }])
        : createRule.mutateAsync([{ creationRuleCreateDto: dto }]));
      onClose();
    } catch {
      // The dialog stays open; the error is shown as a toast.
    }
  };
</script>

<FormModal
  title={rule ? $t('creation_rule_edit') : $t('creation_rule_new')}
  size="large"
  submitText={$t('save')}
  disabled={!isComplete || createRule.isPending || updateRule.isPending}
  {onClose}
  {onSubmit}
>
  <div class="grid gap-6 md:grid-cols-2">
    <div class="flex flex-col gap-4">
      <Field label={$t('creation_rule_when')}>
        <Select
          value={when}
          options={optionsOf(Object.values(CreationWhen), (value) => whenText($t, value))}
          onChange={onWhen}
        />
      </Field>
      {#if when === CreationWhen.Person}
        <Field label={$t('creation_rule_person')}>
          <Button
            variant="outline"
            color="secondary"
            class="w-full justify-start"
            leadingIcon={person.data ? undefined : mdiAccountOutline}
            onclick={choosePerson}
          >
            {#if personId && person.data}
              <img src={getPeopleThumbnailUrl(person.data)} alt="" class="size-7 rounded-full object-cover" />
              {person.data.name || $t('no_name')}
            {:else}
              {$t('select_person')}
            {/if}
          </Button>
        </Field>
      {:else if when === CreationWhen.Words}
        <Field label={$t('creation_rule_words')}>
          <Input bind:value={words} maxlength={100} placeholder={$t('creation_rule_words_example')} />
        </Field>
      {/if}
      <Field label={$t('creation_rule_make')}>
        <Select bind:value={make} options={optionsOf(makesFor(when), (value) => makeText($t, value))} />
      </Field>
      {#if make !== CreationMake.Film}
        <Field label={$t('creation_rule_look')}>
          <Select bind:value={look} options={optionsOf(Object.values(CreationLook), (value) => lookText($t, value))} />
        </Field>
      {/if}
      <Field label={$t('creation_rule_often')}>
        <Select bind:value={often} options={optionsOf(Object.values(CreationOften), (value) => oftenText($t, value))} />
      </Field>
      <Field label={$t('name')}>
        <Input bind:value={name} maxlength={60} placeholder={finalName} />
      </Field>
    </div>

    <figure class="flex flex-col gap-2">
      <div
        class="relative flex aspect-square items-center justify-center rounded-2xl bg-gray-100 p-4 dark:bg-gray-800"
        aria-live="polite"
        data-testid="rule-preview"
      >
        {#if found && found.photos.length > 0}
          <CreationArt
            recipe={{ ...found, make, look }}
            label={$t('creation_rule_preview')}
            class="absolute inset-0 size-full object-contain p-4 drop-shadow-lg"
          />
        {:else if found}
          <p class="text-center text-sm">{$t('creation_rule_preview_none')}</p>
        {:else if isComplete && !preview.isError}
          <LoadingSpinner />
        {/if}
      </div>
      <figcaption class="text-center text-sm text-gray-600 dark:text-gray-300">
        {$t('creation_rule_preview')}
      </figcaption>
    </figure>
  </div>
</FormModal>
