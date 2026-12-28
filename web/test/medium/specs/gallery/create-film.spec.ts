import type { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { servePhotosFromStorage } from '#test/medium/gallery/storage-host.ts';
import { AssetTypeEnum, FilmStatus, type FilmResponseDto } from '@immich/sdk';
import type { Page, Request } from '@playwright/test';

// Create: a selection becomes a film. The browser shows a preview, and the server makes the video.

const addPhotos = (data: MockData, count: number) => {
  const assets = Array.from({ length: count }, (_, index) =>
    factory.asset({ width: index % 2 ? 4000 : 3000, height: index % 2 ? 3000 : 4000 }),
  );
  data.addAssets(assets);
  return assets;
};

/** Ten seconds without sound: five are red and five are blue. */
const VIDEO = Buffer.from(
  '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',
  'base64',
);

/** Part by part, as the server does: without that a browser cannot jump to a later part. */
const serveVideo = (page: Page) =>
  page.route(/\/api\/assets\/[^/]+\/video\/playback/, (route) => {
    const [, from = '0', to] = /bytes=(\d+)-(\d*)/.exec(route.request().headers().range ?? '') ?? [];
    const start = Number(from);
    const end = to ? Number(to) : VIDEO.length - 1;
    return route.fulfill({
      status: 206,
      contentType: 'video/webm',
      headers: { 'Accept-Ranges': 'bytes', 'Content-Range': `bytes ${start}-${end}/${VIDEO.length}` },
      body: VIDEO.subarray(start, end + 1),
    });
  });

/** The color in the middle of the preview: red, blue or something else. */
const middleOf = (page: Page) =>
  page.getByTestId('film').evaluate((element) => {
    const canvas = element as HTMLCanvasElement;
    const [red, , blue] = canvas.getContext('2d')!.getImageData(canvas.width / 2, canvas.height / 2, 1, 1).data;
    return red > 180 && blue < 80 ? 'red' : blue > 180 && red < 80 ? 'blue' : 'other';
  });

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

test('keeps an unfinished film until it is made', async ({ page, data, api }) => {
  const assets = addPhotos(data, 4);
  let films: FilmResponseDto[] = [];
  api.on({
    createFilm: () => {
      films = [FILM];
      return { status: 202, json: FILM };
    },
    getFilms: () => ({ json: films }),
  });
  const title = page.getByLabel('collage_title');
  const chosen = page.getByTestId('film-strip').getByRole('button', { pressed: true });
  await open(page, assets, 'Oslo');
  await title.fill('Oslo in the snow');
  await page.getByTestId('film-strip').getByRole('button').nth(1).click();
  await page.getByRole('button', { name: 'film_shape_square' }).click();
  await page.goto('/create');

  // Other photos are another film.
  await open(page, assets.slice(0, 3), 'Bergen');
  await expect(title).toHaveValue('Bergen');

  await open(page, assets, 'Oslo');
  await expect(title).toHaveValue('Oslo in the snow');
  await expect(chosen).toHaveCount(3);
  await expect(page.getByRole('button', { name: 'film_shape_square' })).toHaveAttribute('aria-pressed', 'true');

  await page.getByRole('button', { name: 'film_make', exact: true }).click();
  await expect(page.getByTestId('films')).toContainText('film_making');
  expect(api.createFilm).toHaveBeenCalled();
  await open(page, assets, 'Oslo');
  await expect(title).toHaveValue('Oslo');
  await expect(chosen).toHaveCount(4);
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

test('shows the chosen part of a video, and sends which one', async ({ page, data, api }) => {
  const [first, last] = addPhotos(data, 2);
  const video = factory.asset({ type: AssetTypeEnum.Video, duration: 10_000, width: 640, height: 480 });
  data.addAssets(video);
  await serveVideo(page);
  api.on({ createFilm: () => ({ status: 202, json: FILM }) });
  await open(page, [first, video, last]);
  const clips = page.getByTestId('film-clips');
  await expect(clips.getByRole('listitem')).toHaveCount(1);
  await expect(clips).toContainText('film_clip_seconds');
  // 3 + 6 + 3 seconds, and the loop's beat makes them a little shorter.
  await expect(page.getByTestId('film-time')).toHaveText('0:00 / 0:11');

  const start = clips.getByRole('slider');
  await start.fill('0.2');
  await expect.poll(() => middleOf(page)).toBe('red');
  await clips.getByRole('button', { name: 'film_clip_shorter' }).click();
  await expect(page.getByTestId('film-time')).toHaveText('0:00 / 0:09');
  await start.fill('6');
  await expect.poll(() => middleOf(page)).toBe('blue');
  await expect(clips.getByRole('button', { name: 'film_clip_shorter' })).toBeDisabled();

  await clips.getByRole('switch').click();
  const sent = page.waitForRequest((request) => request.method() === 'POST' && request.url().endsWith('/api/films'));
  await page.getByRole('button', { name: 'film_make', exact: true }).click();
  const form = await formOf(await sent);
  expect(form).toMatchObject({
    assetIds: JSON.stringify([first.id, video.id, last.id]),
    clips: JSON.stringify([{ assetId: video.id, start: 6, holds: 1 }]),
    clipSound: 'false',
  });
  expect(api.createFilm).toHaveBeenCalled();
});

test('plays a video in step with the film, and keeps its picture when the browser cannot', async ({
  page,
  data,
  api,
}) => {
  const [first, last] = addPhotos(data, 2);
  const video = factory.asset({ type: AssetTypeEnum.Video, duration: 10_000, width: 640, height: 480 });
  data.addAssets(video);
  await serveVideo(page);
  await open(page, [video, first, last]);
  await page.getByTestId('film-clips').getByRole('slider').fill('2');
  await page.getByRole('button', { name: 'play', exact: true }).click();
  await expect.poll(() => middleOf(page)).toBe('red');
  // Three seconds later the video is at five, still in the film.
  await expect.poll(() => middleOf(page), { timeout: 6000 }).toBe('blue');
  await page.getByRole('button', { name: 'pause', exact: true }).click();

  await page.unrouteAll({ behavior: 'ignoreErrors' });
  api.on({ playAssetVideo: () => ({ body: 'no video', contentType: 'video/mp4' }) });
  await open(page, [video, first, last]);
  await expect.poll(() => colorsOf(page)).toBeGreaterThan(4);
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
  await expect(page.getByText('film_items_too_few')).toBeVisible();
  await expect(page.getByRole('button', { name: 'film_make', exact: true })).toBeHidden();

  await open(page, assets);
  await page.getByTestId('film-strip').getByRole('button').first().click();
  await expect(page.getByText('film_items_too_few')).toBeVisible();
  await expect(page.getByRole('button', { name: 'film_make', exact: true })).toBeDisabled();
});

test('does not ask for a film longer than the server makes', async ({ page, data }) => {
  const videos = Array.from({ length: 7 }, () =>
    factory.asset({ type: AssetTypeEnum.Video, duration: 60_000, width: 640, height: 480 }),
  );
  data.addAssets(videos);
  await open(page, videos);
  await page.getByRole('button', { name: 'film_pace_slow' }).click();
  const make = page.getByRole('button', { name: 'film_make', exact: true });
  const longer = page.getByRole('button', { name: 'film_clip_longer' });
  for (let index = 0; index < videos.length; index++) {
    const button = longer.nth(index);
    while (await button.isEnabled()) {
      await button.click();
    }
  }
  await expect(page.getByRole('alert')).toContainText('film_too_long');
  await expect(make).toBeDisabled();

  await page.getByTestId('film-strip').getByRole('button').first().click();
  await page.getByTestId('film-strip').getByRole('button').last().click();
  await expect(page.getByText('film_too_long')).toBeHidden();
  await expect(make).toBeEnabled();
});
