import { createFilterState } from '#lib/components/filter-panel/filter-panel.ts';
import { createMutation } from '#lib/queries/client.ts';
import { updateMyPreferencesMutation } from '#lib/queries/user.query.ts';
import { Route } from '#lib/route.ts';
import { encodeFilterParams } from '#lib/utils/filter-url.ts';
import type { PeopleCollection } from '@immich/sdk';

export const maxCollections = 100;
export const maxCollectionSize = 20;

export const collectionKey = (personIds: string[]): string =>
  personIds
    .map((id) => id.toLowerCase().replace(/^person:/, ''))
    .sort()
    .join(',');

export const collectionHref = (personIds: string[]): string => {
  const params = new URLSearchParams();
  encodeFilterParams(params, { ...createFilterState(), personIds });
  return `${Route.photos()}?${params}`;
};

export const createCollectionMutation = () => {
  const update = createMutation(() =>
    updateMyPreferencesMutation({ error: { toast: 'errors.unable_to_update_settings' } }),
  );
  return {
    get pending(): boolean {
      return update.isPending;
    },
    save(collections: PeopleCollection[], onSuccess?: () => void): void {
      update.mutate([{ userPreferencesUpdateDto: { people: { collections } } }], { onSuccess });
    },
  };
};
