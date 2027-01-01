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
  await page.getByRole('link', { name: collection.name }).click();

  await expect(page).toHaveURL((url) => url.pathname === '/photos');
  await expect(app.timeline.thumbnail(photo)).toBeVisible();
  const expected = collection.personIds.toSorted();
  expect(new URL(page.url()).searchParams.get('people')?.split(',').sort()).toEqual(expected);
  expect(api.getTimeBuckets.calls.at(-1)?.params?.personIds?.toSorted()).toEqual(expected);
  expect(api.getTimeBucket.calls.at(-1)?.params.personIds?.toSorted()).toEqual(expected);
});
