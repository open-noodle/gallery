import type { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { servePhotosFromStorage } from '#test/medium/gallery/storage-host.ts';
import { FilmStatus, type FilmResponseDto } from '@immich/sdk';
import type { Page, Request } from '@playwright/test';

// Create: a selection becomes a film. The browser shows a preview, and the server makes the video.

const addPhotos = (data: MockData, count: number) => {
  const assets = Array.from({ length: count }, (_, index) =>
    factory.asset({ width: index % 2 ? 4000 : 3000, height: index % 2 ? 3000 : 4000 }),
  );
  data.addAssets(assets);
  return assets;
};

const FILM: FilmResponseDto = {
  id: '6d5b1a3e-6c0f-4f0e-8c7b-0f1d2c3b4a59',
  title: 'Oslo',
  status: FilmStatus.Making,
  assetId: null,
  createdAt: '2026-12-25T12:00:00.000Z',
};

/** How many different colors the preview shows: 1 is an empty one. */
const colorsOf = (page: Page) =>
  page.getByTestId('film').evaluate((element) => {
    const canvas = element as HTMLCanvasElement;
    const { data } = canvas.getContext('2d')!.getImageData(0, 0, canvas.width, canvas.height);
    const colors = new Set<number>();
    for (let index = 0; index < data.length; index += 4 * 97) {
      colors.add((data[index] << 16) | (data[index + 1] << 8) | data[index + 2]);
    }
    return colors.size;
  });

/** The fields of the form that was sent, and how large its files are. */
const formOf = async (request: Request) => {
  const type = request.headers()['content-type'];
  const form = await new Response(new Uint8Array(request.postDataBuffer()!), {
    headers: { 'content-type': type },
  }).formData();
  return Object.fromEntries([...form].map(([name, value]) => [name, typeof value === 'string' ? value : value.size]));
};

const open = (page: Page, assets: { id: string }[], title = '') =>
  page.goto(`/create/film?title=${title}&ids=${assets.map(({ id }) => id).join(',')}`);

test('sends the film to the server and shows when it is ready', async ({ page, data, api }) => {
  const assets = addPhotos(data, 4);
  let films: FilmResponseDto[] = [];
  api.on({
    createFilm: () => {
      films = [FILM];
      return { status: 202, json: FILM };
    },
    getFilms: () => ({ json: films }),
  });
  await open(page, assets, 'Oslo');
  await expect.poll(() => colorsOf(page)).toBeGreaterThan(4);
  await expect(page.getByTestId('film-music')).toHaveText('recap_music_finish');

  await page.getByTestId('film-strip').getByRole('button').nth(1).click();
  await page.getByRole('button', { name: 'film_pace_quick' }).click();
  await page.getByRole('button', { name: 'film_shape_square' }).click();
  const sent = page.waitForRequest((request) => request.method() === 'POST' && request.url().endsWith('/api/films'));
  await page.getByRole('button', { name: 'film_make', exact: true }).click();

  const form = await formOf(await sent);
  expect(form).toMatchObject({
    assetIds: JSON.stringify([assets[0].id, assets[2].id, assets[3].id]),
    shape: 'square',
    hold: '1.9048',
    loopSamples: '672000',
    title: 'Oslo',
  });
  expect(form.music).toBeGreaterThan(50_000);
  expect(form.titlePicture).toBeGreaterThan(1000);
  expect(api.createFilm).toHaveBeenCalled();

  await expect(page.getByTestId('films')).toContainText('film_making');
  await expect(page.getByRole('button', { name: 'film_make', exact: true })).toBeDisabled();
  films = [{ ...FILM, status: FilmStatus.Ready, assetId: assets[0].id }];
  await expect(page.getByRole('link', { name: 'film_view' })).toHaveAttribute('href', new RegExp(assets[0].id));

  // Changed, it is another film.
  await page.getByRole('button', { name: 'film_pace_slow' }).click();
  await expect(page.getByRole('button', { name: 'film_make', exact: true })).toBeEnabled();
});

test('sends neither music nor title when there is none', async ({ page, data, api }) => {
  const assets = addPhotos(data, 3);
  api.on({ createFilm: () => ({ status: 202, json: { ...FILM, title: '' } }) });
  await open(page, assets);
  await page.getByTestId('film-music').click();
  await expect(page.getByTestId('recap-music')).toContainText('film_music_none_mood');
  await page.getByRole('radio', { name: 'recap_music_none' }).check({ force: true });
  await page.getByRole('button', { name: 'done' }).click();
  await expect(page.getByTestId('film-music')).toHaveText('recap_music_none');

  const sent = page.waitForRequest((request) => request.method() === 'POST' && request.url().endsWith('/api/films'));
  await page.getByRole('button', { name: 'film_make', exact: true }).click();

  expect(await formOf(await sent)).toEqual({
    assetIds: JSON.stringify(assets.map(({ id }) => id)),
    shape: 'portrait',
    hold: '3',
  });
  expect(api.createFilm).toHaveBeenCalled();
});

test('plays the preview with its music', async ({ page, data }) => {
  await open(page, addPhotos(data, 3), 'Oslo');
  await expect.poll(() => colorsOf(page)).toBeGreaterThan(4);
  const time = page.getByTestId('film-time');
  await expect(time).toHaveText('0:00 / 0:09');

  await page.getByRole('button', { name: 'play', exact: true }).click();
  await expect(time).toHaveText(/^0:0[2-9]/);
  await page.getByRole('button', { name: 'pause', exact: true }).click();
  const paused = await time.textContent();
  await page.waitForTimeout(600);
  await expect(time).toHaveText(paused!);
});

test('says when a film failed, also on the Create page', async ({ page, api }) => {
  api.on({ getFilms: () => ({ json: [{ ...FILM, status: FilmStatus.Failed }] }) });
  await page.goto('/create');
  await expect(page.getByTestId('films')).toContainText('film_failed');
});

test('shows photos that a storage host serves', async ({ page, data, api }) => {
  await using storage = await servePhotosFromStorage(page);
  api.on({ createFilm: () => ({ status: 202, json: FILM }) });
  await open(page, addPhotos(data, 3), 'Oslo');
  await expect.poll(() => colorsOf(page)).toBeGreaterThan(4);
  expect(storage.requests.some(({ hasOrigin }) => hasOrigin)).toBe(true);
});

test('needs three photos', async ({ page, data }) => {
  const assets = addPhotos(data, 3);
  await open(page, assets.slice(0, 2));
  await expect(page.getByText('film_too_few')).toBeVisible();
  await expect(page.getByRole('button', { name: 'film_make', exact: true })).toBeHidden();

  await open(page, assets);
  await page.getByTestId('film-strip').getByRole('button').first().click();
  await expect(page.getByText('film_too_few')).toBeVisible();
  await expect(page.getByRole('button', { name: 'film_make', exact: true })).toBeDisabled();
});
