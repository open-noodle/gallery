import { queryClient } from '#lib/queries/client.ts';
import { getMyPreferencesQuery, getMyUserQuery } from '#lib/queries/user.query.ts';

/** Signs the auth manager out: its user and preferences live in the query cache (immich-33371). */
export const resetAuth = () => {
  queryClient.removeQueries({ queryKey: getMyUserQuery().queryKey });
  queryClient.removeQueries({ queryKey: getMyPreferencesQuery().queryKey });
};
