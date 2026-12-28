import { queryClient } from '#lib/queries/client.ts';
import { FilmStatus, createFilm, getFilms, type FilmCreateDto, type FilmResponseDto } from '@immich/sdk';
import { queryOptions } from '@tanstack/svelte-query';

const POLL_MS = 3000;

/** The films of the last days. Asks again while one of them is being made. */
export const filmsQuery = () =>
  queryOptions({
    queryKey: ['films'],
    queryFn: ({ signal }) => getFilms({ signal }),
    staleTime: 0,
    refetchInterval: ({ state }) => (state.data?.some(({ status }) => status === FilmStatus.Making) ? POLL_MS : false),
  });

export const makeFilm = async ({ assetIds, clips, ...film }: FilmCreateDto) => {
  // A form has no arrays, and the SDK would send one field per photo.
  const filmCreateDto = {
    ...film,
    assetIds: JSON.stringify(assetIds),
    ...(clips && { clips: JSON.stringify(clips) }),
  } as unknown as FilmCreateDto;
  const made = await createFilm({ filmCreateDto });
  await queryClient.cancelQueries({ queryKey: filmsQuery().queryKey });
  queryClient.setQueryData<FilmResponseDto[]>(filmsQuery().queryKey, (films) => [made, ...(films ?? [])]);
  return made;
};
