import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { opaquePng } from '#test/common/helpers.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { restoreViewport } from '#test/medium/gallery/viewport.ts';
import { Type, type PeopleCollection } from '@immich/sdk';

test.afterEach(restoreViewport);

test('opening a saved collection on a narrow screen loads the timeline with every person', async ({
  page,
  data,
  api,
  app,
}) => {
  const alice = crypto.randomUUID();
  const bob = crypto.randomUUID();
  const carol = crypto.randomUUID();
  const collection: PeopleCollection = {
    name: 'Family',
    personIds: [`person:${alice}`, `space-person:${bob}`, carol],
  };
  const people = [
    factory.person({ name: 'Alice', id: alice, filterId: `person:${alice}` }),
    factory.person({
      name: 'Bob',
      filterId: `space-person:${bob}`,
      primaryProfile: { type: Type.SpacePerson, id: bob, spaceId: crypto.randomUUID() },
    }),
    factory.person({ name: 'Carol', id: carol }),
  ];
  const photo = factory.asset({ people });
  const preferences = factory.preferences();
  preferences.people.collections = [collection];
  data.setPreferences(preferences).addPeople(people).addAssets(photo);
  api.on({ getSpacePersonThumbnail: () => ({ body: opaquePng, contentType: 'image/png' }) });

  await page.setViewportSize({ width: 390, height: 800 });
  await page.goto(Route.people());
  const create = page.getByRole('button', { name: 'people_collection_create' });
  const header = page.getByTestId('page-header');
  await expect(header).toBeInViewport({ ratio: 1 });
  await expect(create).toBeInViewport({ ratio: 1 });
  const titleBox = (await header.boundingBox())!;
  const buttonBox = (await create.boundingBox())!;
  expect(buttonBox.y).toBeLessThan(titleBox.y + titleBox.height);
  expect(titleBox.y).toBeLessThan(buttonBox.y + buttonBox.height);
  await expect(page.getByText('people_collections', { exact: true })).toBeVisible();
  const card = page.getByRole('link', { name: collection.name });
  const cover = card.locator('img');
  await expect(cover).toHaveAttribute('src', new RegExp(`/assets/${photo.id}/thumbnail`));
  await expect(cover).toBeVisible();
  await expect.poll(() => cover.evaluate((image: HTMLImageElement) => image.naturalWidth)).toBeGreaterThan(0);
  expect(api.searchAssets).toHaveBeenCalledWith({
    body: expect.objectContaining({ personIds: collection.personIds, size: 1, withSharedSpaces: true }),
  });
  const aliceLink = page.getByRole('link', { name: 'Alice' });
  await expect(aliceLink).toBeVisible();
  const imageBox = (await cover.boundingBox())!;
  const nameBox = (await card.getByText(collection.name, { exact: true }).boundingBox())!;
  expect(nameBox.y).toBeGreaterThanOrEqual(imageBox.y);
  expect(nameBox.y + nameBox.height).toBeLessThanOrEqual(imageBox.y + imageBox.height);
  expect(imageBox.y + imageBox.height).toBeLessThanOrEqual((await aliceLink.boundingBox())!.y);
  await card.click();

  await expect(page).toHaveURL((url) => url.pathname === '/photos');
  await expect(app.timeline.thumbnail(photo)).toBeVisible();
  const expected = collection.personIds.toSorted();
  expect(new URL(page.url()).searchParams.get('people')?.split(',').sort()).toEqual(expected);
  expect(api.getTimeBuckets.calls.at(-1)?.params?.personIds?.toSorted()).toEqual(expected);
  expect(api.getTimeBucket.calls.at(-1)?.params.personIds?.toSorted()).toEqual(expected);
});
