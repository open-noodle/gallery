const asQueryString = (values: Record<string, string | undefined>) => {
  const params = new URLSearchParams(Object.entries(values).filter((entry): entry is [string, string] => !!entry[1]));
  const query = params.toString();
  return query ? `?${query}` : '';
};

/** URLs of the Create pages, kept out of upstream's `Route` so that file stays upstream text. */
export const CreateRoute = {
  create: (params?: { describe?: string }) => '/create' + asQueryString({ describe: params?.describe }),
  /** `count` of the photos start out on the page; the others are there to choose from. */
  collage: ({ ids, title, count }: { ids: string[]; title?: string; count?: number }) =>
    '/create/collage' + asQueryString({ ids: ids.join(','), title, count: count?.toString() }),
  creations: (params?: { id?: string }) => '/create/creations' + (params?.id ? `#${params.id}` : ''),
  creationRules: () => '/create/creations/rules',
  /** `creationId` is the suggestion it was opened from. */
  film: ({ ids, title, creationId }: { ids: string[]; title?: string; creationId?: string }) =>
    '/create/film' + asQueryString({ ids: ids.join(','), title, creation: creationId }),
};
