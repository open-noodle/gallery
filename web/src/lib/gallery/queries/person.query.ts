import { asMutation, queryClient } from '#lib/queries/client.ts';
import { QueryKeys } from '#lib/queries/query-keys.ts';
import { deletePerson } from '@immich/sdk';

export const deletePersonMutation = () =>
  asMutation(deletePerson, { onSuccess: () => queryClient.invalidateQueries({ queryKey: QueryKeys.people() }) });
