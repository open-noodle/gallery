import type { MockData } from '#test/common/data.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { servePhotosFromStorage } from '#test/medium/gallery/storage-host.ts';
import {
  AssetMediaStatus,
  CreationLook,
  CreationMake,
  CreationOften,
  CreationWhen,
  FilmStatus,
  type CreationResponseDto,
  type CreationRuleResponseDto,
} from '@immich/sdk';
import type { Locator, Page, Route } from '@playwright/test';

// Creations: suggestions next to the memories, saved or turned down, and the rules behind them.

const RULE_ID = '6e0f5b1c-3c35-4b43-8d2e-000000000001';
const OWN_ID = '6e0f5b1c-3c35-4b43-8d2e-000000000002';
const CREATION_ID = '6e0f5b1c-3c35-4b43-8d2e-0000000000aa';

const rule = (values: Partial<CreationRuleResponseDto> = {}): CreationRuleResponseDto => ({
  id: RULE_ID,
  fixedKey: 'trip_collage',
  name: '',
  when: CreationWhen.Trip,
  personId: null,
  words: null,
  make: CreationMake.Collage,
  look: CreationLook.None,
  often: CreationOften.Month,
  isEnabled: true,
  ...values,
});
const own = (values: Partial<CreationRuleResponseDto> = {}) =>
  rule({ id: OWN_ID, fixedKey: null, name: 'Garden', when: CreationWhen.Words, words: 'flowers', ...values });

const addPhotos = (data: MockData, count: number) => {
  const assets = Array.from({ length: count }, (_, index) =>
    factory.asset({ width: index % 2 ? 4000 : 3000, height: index % 2 ? 3000 : 4000 }),
  );
  data.addAssets(assets);
  return assets.map(({ id, thumbhash, width, height }) => ({
    id,
    thumbhash,
    width,
    height,
    duration: null,
    takenAt: '2026-12-20T10:00:00.000Z',
  }));
};

const creation = (
  photos: CreationResponseDto['photos'],
  values: Partial<CreationResponseDto> = {},
): CreationResponseDto => ({
  id: CREATION_ID,
  rule: rule(),
  when: CreationWhen.Trip,
  make: CreationMake.Collage,
  look: CreationLook.None,
  place: 'Oslo',
  photos,
  createdAt: '2026-12-24T00:00:00.000Z',
  ...values,
});

/** A picture of its own for each photo, so it shows which one is drawn. */
const serveColors = async (page: Page, photos: CreationResponseDto['photos']) => {
  const url = /\/api\/assets\/[^/]+\/thumbnail/;
  const serve = (route: Route) => {
    const index = photos.findIndex(({ id }) => route.request().url().includes(id));
    const body = `<svg xmlns="http://www.w3.org/2000/svg" width="900" height="1200"><rect width="900" height="1200" fill="hsl(${index * 50} 70% 50%)"/><rect width="450" height="600" fill="#123"/></svg>`;
    return route.fulfill({ contentType: 'image/svg+xml', body });
  };
  await page.route(url, serve);
  return { [Symbol.asyncDispose]: () => page.unroute(url, serve) };
};

const pixelsOf = (art: Locator) =>
  art.evaluate((element) => {
    const canvas = element as HTMLCanvasElement;
    const { data } = canvas.getContext('2d')!.getImageData(0, 0, canvas.width, canvas.height);
    return Array.from({ length: Math.floor(data.length / 388) }, (_, index) => [
      ...data.slice(index * 388, index * 388 + 3),
    ]);
  });
/** How many different colors a drawing shows: 1 is an empty page. */
const countColors = async (art: Locator) => {
  const pixels = await pixelsOf(art);
  return new Set(pixels.map((color) => color.join(','))).size;
};
/** How far its colors are from gray at most: 0 is black and white. */
const colorfulness = async (art: Locator) => {
  const pixels = await pixelsOf(art);
  return Math.max(...pixels.map((color) => Math.max(...color) - Math.min(...color)));
};

test('a creation stands in the memories row and is saved as a new photo', async ({ page, data, api }) => {
  const photos = addPhotos(data, 5);
  let open = [creation(photos.slice(0, 4))];
  api.on({
    getCreations: () => ({ json: open }),
    uploadAsset: () => ({ status: 201, json: { id: photos[4].id, status: AssetMediaStatus.Created } }),
    updateCreation: () => {
      open = [];
      return { status: 204 };
    },
  });
  await page.goto('/photos');
  const card = page.getByTestId('creation-card');
  await expect(card).toContainText('creation_make_collage');
  await expect(card).toContainText('creation_when_trip · Oslo');
  await expect.poll(() => countColors(card.getByTestId('creation-art'))).toBeGreaterThan(4);
  await card.click();

  await expect(page).toHaveURL(/\/create\/creations#/);
  const item = page.getByRole('article', { name: 'creation_make_collage' });
  await expect.poll(() => countColors(item.getByTestId('creation-art'))).toBeGreaterThan(4);
  expect(api.uploadAsset).not.toHaveBeenCalled();
  await item.getByRole('button', { name: 'save', exact: true }).click();

  await expect(item.getByRole('link', { name: 'collage_view' })).toHaveAttribute('href', new RegExp(photos[4].id));
  expect(api.uploadAsset).toHaveBeenCalled();
  expect(api.updateCreation).toHaveBeenCalledWith({
    params: { id: CREATION_ID },
    body: { status: 'saved', assetId: photos[4].id },
  });

  await page.goBack();
  await expect(page.getByTestId('creation-card')).toHaveCount(0);
});

test('a photo with a look is stacked with its original, in the stack that one is in', async ({ page, data, api }) => {
  const [original, copy, top] = addPhotos(data, 3);
  data.createStack({ assetIds: [top.id, original.id] });
  api.on({
    getCreations: () => ({
      json: [creation([original], { when: CreationWhen.Favorite, make: CreationMake.Styled, look: CreationLook.Noir })],
    }),
    uploadAsset: () => ({ status: 201, json: { id: copy.id, status: AssetMediaStatus.Created } }),
    updateCreation: () => ({ status: 204 }),
  });
  await page.goto('/create/creations');
  const item = page.getByTestId('creation');
  await expect.poll(() => countColors(item.getByTestId('creation-art'))).toBeGreaterThan(4);
  await item.getByRole('button', { name: 'save', exact: true }).click();

  await expect(item).toContainText('creation_saved_stacked');
  expect(api.uploadAsset).toHaveBeenCalled();
  expect(api.updateCreation).toHaveBeenCalledWith({
    params: { id: CREATION_ID },
    body: { status: 'saved', assetId: copy.id },
  });
  expect(api.createStack).toHaveBeenCalledWith({ body: { assetIds: [top.id, original.id, copy.id] } });
});

test('draws a look on a photo that a storage host serves, and saves it', async ({ page, data, api }) => {
  await using storage = await servePhotosFromStorage(page);
  const [original, copy] = addPhotos(data, 2);
  api.on({
    getCreations: () => ({
      json: [creation([original], { when: CreationWhen.Favorite, make: CreationMake.Styled, look: CreationLook.Noir })],
    }),
    uploadAsset: () => ({ status: 201, json: { id: copy.id, status: AssetMediaStatus.Created } }),
    updateCreation: () => ({ status: 204 }),
  });
  await page.goto('/create/creations');
  const item = page.getByTestId('creation');
  await expect.poll(() => countColors(item.getByTestId('creation-art'))).toBeGreaterThan(4);
  expect(await colorfulness(item.getByTestId('creation-art'))).toBeLessThan(3);

  await item.getByRole('button', { name: 'save', exact: true }).click();

  await expect(item).toContainText('creation_saved_stacked');
  expect(storage.requests.some(({ hasOrigin }) => hasOrigin)).toBe(true);
  expect(api.uploadAsset).toHaveBeenCalled();
  expect(api.updateCreation).toHaveBeenCalledWith({
    params: { id: CREATION_ID },
    body: { status: 'saved', assetId: copy.id },
  });
  expect(api.createStack).toHaveBeenCalledWith({ body: { assetIds: [original.id, copy.id] } });
});

test('a flipbook moves, and is saved as a GIF', async ({ page, data, api }) => {
  const photos = addPhotos(data, 6);
  await using _ = await serveColors(page, photos);
  // The tests ask for less motion otherwise.
  await page.emulateMedia({ reducedMotion: 'no-preference' });
  api.on({
    getCreations: () => ({
      json: [creation(photos.slice(0, 5), { when: CreationWhen.Burst, make: CreationMake.Flipbook, place: null })],
    }),
    uploadAsset: () => ({ status: 201, json: { id: photos[5].id, status: AssetMediaStatus.Created } }),
    updateCreation: () => ({ status: 204 }),
  });
  let sent = Buffer.alloc(0);
  page.on('request', (request) => {
    if (request.method() === 'POST' && new URL(request.url()).pathname.endsWith('/assets')) {
      sent = request.postDataBuffer() ?? sent;
    }
  });
  await page.goto('/create/creations');
  const item = page.getByRole('article', { name: 'creation_make_flipbook' });
  const art = item.getByTestId('creation-art');
  await expect.poll(() => countColors(art)).toBeGreaterThan(1);
  // Its five photos, one after another.
  const seen = new Set<string>();
  await expect
    .poll(
      async () => {
        const pixels = await pixelsOf(art);
        seen.add(pixels.at(-1)!.join(','));
        return seen.size;
      },
      { intervals: [90] },
    )
    .toBe(5);

  await item.getByRole('button', { name: 'save', exact: true }).click();
  await expect(item).toContainText('creation_saved');
  await expect(item).not.toContainText('creation_saved_stacked');
  expect(api.uploadAsset).toHaveBeenCalled();
  expect(api.updateCreation).toHaveBeenCalledWith({
    params: { id: CREATION_ID },
    body: { status: 'saved', assetId: photos[5].id },
  });
  expect(sent.includes('.gif"')).toBe(true);
  const file = sent.subarray(sent.indexOf('GIF89a'));
  expect([file.readUInt16LE(6), file.readUInt16LE(8)]).toEqual([600, 800]);
  await page.emulateMedia({ reducedMotion: 'reduce' });
});

test('a film opens in the film maker, and is answered once it is sent', async ({ page, data, api }) => {
  const photos = addPhotos(data, 9);
  await using _ = await serveColors(page, photos);
  let open = [
    creation(photos, { make: CreationMake.Film, rule: rule({ fixedKey: 'trip_film', make: CreationMake.Film }) }),
  ];
  api.on({
    getCreations: () => ({ json: open }),
    createFilm: () => ({
      status: 201,
      json: {
        id: OWN_ID,
        title: 'Oslo',
        status: FilmStatus.Making,
        assetId: null,
        createdAt: '2026-12-25T00:00:00.000Z',
      },
    }),
    updateCreation: () => {
      open = [];
      return { status: 204 };
    },
  });
  await page.goto('/create/creations');
  const item = page.getByRole('article', { name: 'creation_make_film' });
  await expect(item).toContainText('creation_when_trip · Oslo');
  const art = item.getByTestId('creation-art');
  await expect.poll(() => countColors(art)).toBeGreaterThan(4);
  // Most of the photos are upright, and so is the film. A strip of film marks it, and nothing in the middle asks to be played.
  const [ratio, middle, mark, around] = await art.evaluate((element) => {
    const canvas = element as HTMLCanvasElement;
    const side = Math.min(canvas.width, canvas.height) * 0.16;
    const at = (x: number, y: number) => [
      ...canvas.getContext('2d')!.getImageData(Math.round(x), Math.round(y), 1, 1).data.slice(0, 3),
    ];
    const [left, top] = [canvas.width - side * 1.35, side * 0.35];
    return [
      canvas.width / canvas.height,
      at(canvas.width * 0.6, canvas.height * 0.6),
      at(left + side * 0.5, top + side * 0.34),
      at(left + side * 0.5, top + side * 0.1),
    ] as const;
  });
  expect(ratio).toBeCloseTo(9 / 16, 1);
  // The first photo is red.
  expect(middle[0]).toBeGreaterThan(200);
  expect(Math.max(middle[1], middle[2])).toBeLessThan(60);
  expect(mark).toEqual([255, 255, 255]);
  expect(Math.max(...around)).toBeLessThan(100);
  await expect(item.getByRole('button', { name: 'save', exact: true })).toHaveCount(0);

  await item.getByRole('link', { name: 'create_film' }).click();
  await expect(page.getByLabel('collage_title')).toHaveValue('Oslo');
  await expect(page.getByTestId('film-strip').getByRole('button', { pressed: true })).toHaveCount(9);
  expect(api.updateCreation).not.toHaveBeenCalled();

  await page.getByRole('button', { name: 'film_make', exact: true }).click();
  await expect(page.getByRole('button', { name: 'film_make', exact: true })).toBeDisabled();
  await expect.poll(() => open.length).toBe(0);
  expect(api.updateCreation).toHaveBeenCalledWith({ params: { id: CREATION_ID }, body: { status: 'saved' } });
  expect(api.createFilm).toHaveBeenCalled();
  expect(api.uploadAsset).not.toHaveBeenCalled();
  await page.goto('/photos');
  await expect(page.getByTestId('creation-card')).toHaveCount(0);
});

test('a rule can make a film, which has no look', async ({ page, data, api }) => {
  const photos = addPhotos(data, 8);
  await using _ = await serveColors(page, photos);
  api.on({
    getCreationRules: () => ({ json: [own({ look: CreationLook.Noir })] }),
    previewCreationRule: () => ({ json: { photos, place: null } }),
    updateCreationRule: () => ({ json: own({ make: CreationMake.Film }) }),
  });
  await page.goto('/create/creations/rules');
  await page.getByRole('button', { name: 'edit' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog.getByText('creation_rule_look')).toBeVisible();
  await dialog.getByLabel('creation_rule_make').click();
  await page.getByRole('option', { name: 'creation_make_film' }).click();
  await expect(dialog.getByText('creation_rule_look')).toHaveCount(0);
  await expect.poll(() => countColors(dialog.getByTestId('creation-art'))).toBeGreaterThan(4);
  await dialog.getByRole('button', { name: 'save', exact: true }).click();
  await expect
    .poll(() => api.updateCreationRule)
    .toHaveBeenCalledWith({
      params: { id: OWN_ID },
      body: expect.objectContaining({ make: 'film', look: 'none', when: 'words' }),
    });
});

test('a flipbook stands still for those who want less motion', async ({ page, data, api }) => {
  const photos = addPhotos(data, 5);
  await using _ = await serveColors(page, photos);
  api.on({
    getCreations: () => ({ json: [creation(photos, { when: CreationWhen.Burst, make: CreationMake.Flipbook })] }),
  });
  await page.goto('/create/creations');
  const art = page.getByTestId('creation-art');
  await expect.poll(() => countColors(art)).toBeGreaterThan(1);
  const first = JSON.stringify(await pixelsOf(art));
  // Long enough for three of its photos at the usual speed.
  await page.waitForTimeout(1500);
  expect(JSON.stringify(await pixelsOf(art))).toBe(first);
});

test('one that is not wanted offers to turn its rule off', async ({ page, data, api }) => {
  const photos = addPhotos(data, 2);
  let open = [
    creation(photos.slice(0, 1), {
      make: CreationMake.Styled,
      look: CreationLook.Noir,
      when: CreationWhen.Words,
      rule: own(),
      place: null,
    }),
    creation(photos, { id: OWN_ID, rule: rule({ fixedKey: 'then_and_now' }), make: CreationMake.ThenAndNow }),
  ];
  api.on({
    getCreations: () => ({ json: open }),
    updateCreation: ({ params }) => {
      open = open.filter(({ id }) => id !== params.id);
      return { status: 204 };
    },
    updateCreationRule: () => ({ json: own({ isEnabled: false }) }),
  });
  await page.goto('/create/creations');
  const noir = page.getByRole('article', { name: 'creation_look_noir' });
  await expect.poll(() => countColors(noir.getByTestId('creation-art'))).toBeGreaterThan(1);
  expect(await colorfulness(noir.getByTestId('creation-art'))).toBe(0);

  await noir.getByRole('button', { name: 'creation_not_for_me' }).click();
  await noir.getByRole('button', { name: 'creation_turn_rule_off' }).click();
  await expect(noir).toHaveCount(0);
  const body = { status: 'dismissed' };
  expect(api.updateCreation).toHaveBeenCalledWith({ params: { id: CREATION_ID }, body });
  expect(api.updateCreationRule).toHaveBeenCalledWith({ params: { id: OWN_ID }, body: { isEnabled: false } });

  const then = page.getByRole('article', { name: 'creation_make_then_and_now' });
  await then.getByRole('button', { name: 'creation_not_for_me' }).click();
  await then.getByRole('button', { name: 'creation_just_this' }).click();
  await expect(page.getByText('creations_empty')).toBeVisible();
  // Its rule stays on: another call would fail the test.
  expect(api.updateCreation).toHaveBeenCalledWith({ params: { id: OWN_ID }, body });
});

test('writes a rule with a preview of what it finds', async ({ page, data, api }) => {
  const photos = addPhotos(data, 4);
  const looked: string[] = [];
  api.on({
    getCreationRules: () => ({ json: [rule()] }),
    previewCreationRule: ({ body }) => {
      looked.push(`${body.when} ${body.words ?? ''}`.trim());
      return { json: { photos: body.words ? photos : [], place: null } };
    },
    createCreationRule: ({ body }) => ({
      status: 201,
      json: own({ ...body, words: 'flowers in a garden', personId: null }),
    }),
  });
  await page.goto('/create/creations/rules');
  await page.getByRole('button', { name: 'creation_rule_new' }).click();
  const dialog = page.getByRole('dialog');
  await expect(dialog.getByText('creation_rule_preview_none')).toBeVisible();

  const choose = async (field: string, option: string) => {
    await dialog.getByLabel(field).click();
    await page.getByRole('option', { name: option }).click();
  };
  await choose('creation_rule_when', 'creation_when_words');
  await expect(dialog.getByRole('button', { name: 'save' })).toBeDisabled();
  await dialog.getByLabel('creation_rule_words').fill('flowers in a garden');
  await expect(dialog.getByTestId('creation-art')).toBeVisible();
  await choose('creation_rule_make', 'creation_make_strip');
  await choose('creation_rule_look', 'creation_look_candy');
  await choose('creation_rule_often', 'creation_often_day');
  await expect.poll(() => countColors(dialog.getByTestId('creation-art'))).toBeGreaterThan(4);
  expect(looked).not.toContain('words flowers');

  await dialog.getByRole('button', { name: 'save' }).click();
  await expect(dialog).toHaveCount(0);
  expect(api.createCreationRule).toHaveBeenCalledWith({
    body: {
      name: 'flowers in a garden',
      when: 'words',
      words: 'flowers in a garden',
      make: 'strip',
      look: 'candy',
      often: 'day',
    },
  });
  await expect(page.getByRole('region', { name: 'creation_rules_own' }).getByRole('listitem')).toContainText(
    'flowers in a garden · creation_make_strip · creation_look_candy · creation_often_day',
  );
});

test('a then and now is only offered where it can be made', async ({ page, api }) => {
  api.on({
    getCreationRules: () => ({ json: [own({ when: CreationWhen.Place, words: null, make: CreationMake.ThenAndNow })] }),
  });
  await page.goto('/create/creations/rules');
  await page.getByRole('button', { name: 'edit' }).click();
  const dialog = page.getByRole('dialog');
  await dialog.getByLabel('creation_rule_when').click();
  await page.getByRole('option', { name: 'creation_when_pet' }).click();
  await dialog.getByLabel('creation_rule_make').click();
  await expect(page.getByRole('option')).toHaveText([
    'creation_make_collage',
    'creation_make_strip',
    'creation_make_styled',
    'creation_make_film',
  ]);
});

test('the rules lead back to the creations', async ({ page, api }) => {
  api.on({ getCreationRules: () => ({ json: [rule()] }), getCreations: () => ({ json: [] }) });
  await page.goto('/create/creations/rules');
  await page.getByRole('link', { name: 'back' }).click();
  await expect(page).toHaveURL(/\/create\/creations$/);
  await expect(page.getByText('creations_empty')).toBeVisible();
});

test('turns a ready-made rule off, and back when that fails', async ({ page, api, logger }) => {
  let isBroken = false;
  api.on({
    getCreationRules: () => ({ json: [rule(), own()] }),
    updateCreationRule: ({ body }) =>
      isBroken
        ? { status: 500, json: { message: 'Server error', statusCode: 500 } }
        : { json: rule({ isEnabled: body.isEnabled }) },
    deleteCreationRule: () => ({ status: 204 }),
  });
  await page.goto('/create/creations/rules');
  const trips = page.getByRole('switch', { name: 'creation_fixed_trip_collage' });
  await trips.click();
  await expect(trips).not.toBeChecked();
  expect(api.updateCreationRule).toHaveBeenCalledWith({ params: { id: RULE_ID }, body: { isEnabled: false } });
  isBroken = true;
  await trips.click();
  await expect(page.getByText('Server error')).toBeVisible();
  expect(logger.error).toHaveBeenCalledWith(/500/);
  expect(api.updateCreationRule).toHaveBeenCalledWith({ params: { id: RULE_ID }, body: { isEnabled: true } });
  await expect(trips).not.toBeChecked();

  // Only a rule of one's own can be changed or deleted.
  await expect(page.getByRole('button', { name: 'delete' })).toHaveCount(1);
  await page.getByRole('button', { name: 'delete' }).click();
  await page.getByRole('dialog').getByRole('button', { name: 'delete' }).click();
  await expect(page.getByRole('region', { name: 'creation_rules_own' })).toHaveCount(0);
  expect(api.deleteCreationRule).toHaveBeenCalledWith({ params: { id: OWN_ID } });
});
