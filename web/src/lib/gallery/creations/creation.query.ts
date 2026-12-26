import { asMutation, queryClient } from '#lib/queries/client.ts';
import {
  CreationAnswer,
  createCreationRule,
  deleteCreationRule,
  getCreationRules,
  getCreations,
  previewCreationRule,
  updateCreation,
  updateCreationRule,
  type CreationRecipeDto,
  type CreationResponseDto,
  type CreationRuleResponseDto,
} from '@immich/sdk';
import { queryOptions } from '@tanstack/svelte-query';

const keys = {
  open: ['creations', 'open'],
  rules: ['creations', 'rules'],
  preview: (recipe: CreationRecipeDto) => ['creations', 'preview', recipe],
};

export const creationsQuery = () =>
  queryOptions({ queryKey: keys.open, queryFn: ({ signal }) => getCreations({ signal }) });

export const creationRulesQuery = () =>
  queryOptions({
    queryKey: keys.rules,
    queryFn: ({ signal }) => getCreationRules({ signal }),
    meta: { error: { toast: 'errors.something_went_wrong' } },
  });

export const creationPreviewQuery = (creationRecipeDto: CreationRecipeDto) =>
  queryOptions({
    queryKey: keys.preview(creationRecipeDto),
    queryFn: ({ signal }) => previewCreationRule({ creationRecipeDto }, { signal }),
  });

export const updateCreationMutation = () =>
  asMutation(updateCreation, {
    onSuccess: (_, [{ id }]) => {
      queryClient.setQueryData<CreationResponseDto[]>(keys.open, (creations) =>
        creations?.filter((creation) => creation.id !== id),
      );
    },
  });

/** Its film is being made. One that was answered elsewhere meanwhile needs no answer. */
export const answerWithFilm = async (id: string) => {
  await updateCreation({ id, creationUpdateDto: { status: CreationAnswer.Saved } }).catch(() => {});
  await queryClient.invalidateQueries({ queryKey: keys.open });
};

const updateRules = (update: (rules: CreationRuleResponseDto[]) => CreationRuleResponseDto[]) =>
  queryClient.setQueryData<CreationRuleResponseDto[]>(keys.rules, (rules) => rules && update(rules));

export const createCreationRuleMutation = () =>
  asMutation(createCreationRule, { onSuccess: (rule) => updateRules((rules) => [rule, ...rules]) });

export const updateCreationRuleMutation = () =>
  asMutation(updateCreationRule, {
    onSuccess: (rule) => updateRules((rules) => rules.map((item) => (item.id === rule.id ? rule : item))),
  });

export const deleteCreationRuleMutation = () =>
  asMutation(deleteCreationRule, {
    onSuccess: (_, [{ id }]) => updateRules((rules) => rules.filter((rule) => rule.id !== id)),
  });
