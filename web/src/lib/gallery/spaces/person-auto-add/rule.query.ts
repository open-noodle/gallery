import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { asMutation, queryClient } from '#lib/queries/client.ts';
import { handleError } from '#lib/utils/handle-error.ts';
import { getFormatter } from '#lib/utils/i18n.ts';
import {
  SpacePersonResult,
  decideSpacePersonMatches,
  deleteSpacePersonRule,
  getSpacePersonRule,
  isHttpError,
  listSpacePersonMatches,
  listSpacePersonProfiles,
  pauseSpacePersonRule,
  setSpacePersonRule,
  type SpacePersonDecisionDto,
} from '@immich/sdk';
import { toastManager } from '@immich/ui';
import { infiniteQueryOptions, queryOptions } from '@tanstack/svelte-query';

export type RuleScope = { spaceId: string; userId: string };
export const ruleKey = ({ userId, spaceId }: RuleScope) => ['space-person-rule', userId, spaceId];

const privateQuery = { gcTime: 0, staleTime: 0, retry: false };

export const getRuleQuery = (scope: RuleScope) =>
  queryOptions({
    ...privateQuery,
    queryKey: ruleKey(scope),
    queryFn: ({ signal }) => getSpacePersonRule({ spaceId: scope.spaceId }, { signal }),
  });

const pagination = {
  ...privateQuery,
  initialPageParam: undefined as string | undefined,
};

export const getProfilesQuery = (scope: RuleScope, revision: string | null, search: string) =>
  infiniteQueryOptions({
    ...pagination,
    queryKey: [...ruleKey(scope), revision, 'profiles', search],
    queryFn: ({ signal, pageParam }) =>
      listSpacePersonProfiles({ spaceId: scope.spaceId, search: search || undefined, cursor: pageParam }, { signal }),
    getNextPageParam: (page) => page.nextCursor,
  });

export const getMatchesQuery = (scope: RuleScope, revision: string, source: SpacePersonDecisionDto['source']) =>
  infiniteQueryOptions({
    ...pagination,
    queryKey: [...ruleKey(scope), revision, 'matches', source],
    queryFn: ({ signal, pageParam }) =>
      listSpacePersonMatches({ spaceId: scope.spaceId, source, cursor: pageParam }, { signal }),
    getNextPageParam: (page) => page.nextCursor,
  });

const mutationOptions = (scope: RuleScope) => ({
  gcTime: 0,
  meta: { error: { toast: false } } as const,
  onError: async (error: Error) => {
    const $t = await getFormatter();
    if (isHttpError(error) && error.status === 409) {
      toastManager.info($t('space_auto_add_stale'));
    } else {
      handleError(error, $t('errors.something_went_wrong'));
    }
  },
  onSettled: () => queryClient.invalidateQueries({ queryKey: ruleKey(scope) }),
});

export const setRuleMutation = (scope: RuleScope) =>
  asMutation(setSpacePersonRule, {
    ...mutationOptions(scope),
    onSuccess: (rule) => queryClient.setQueryData(ruleKey(scope), rule),
  });
export const pauseRuleMutation = (scope: RuleScope) => asMutation(pauseSpacePersonRule, mutationOptions(scope));
export const deleteRuleMutation = (scope: RuleScope) => asMutation(deleteSpacePersonRule, mutationOptions(scope));

export const decideMutation = (scope: RuleScope, hiddenFromMyTimeline: boolean) =>
  asMutation(decideSpacePersonMatches, {
    ...mutationOptions(scope),
    onSuccess: ({ items }) => {
      const assetIds = items
        .filter(({ result }) => result === SpacePersonResult.Published)
        .map(({ assetId }) => assetId);
      if (assetIds.length > 0) {
        eventManager.emit('SpaceAddAssets', { assetIds, spaceId: scope.spaceId, hiddenFromMyTimeline });
      }
    },
  });
