import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { yearMonthOf } from '#test/common/timeline.ts';
import { expect, test } from '#test/medium/fixtures.ts';

// Gallery's version of upstream's "switching person from the viewer keeps loading the new timeline" (immich-33986):
// the viewer's person link opens the timeline filtered to that person, and that timeline must keep loading.
test('switching person from the viewer keeps loading the filtered timeline', async ({ page, data, app }) => {
  const alice = factory.person({ name: 'Alice' });
  const bob = factory.person({ name: 'Bob' });
  const bobAssets = factory.timeline({ years: 1 }).map((asset) => ({ ...asset, people: [bob] }));
  const shared = factory.asset({ people: [alice, bob], fileCreatedAt: '2025-06-01T12:00:00.000Z' });
  data
    .addAssets([shared, ...bobAssets])
    .addPeople([alice, bob])
    .addFaces(shared.id, [factory.face({ person: alice }), factory.face({ person: bob })]);
  await page.goto(Route.viewPerson(alice));
  await app.timeline.thumbnail(shared).click();
  await app.viewer.waitForAsset(shared);
  await app.viewer.openDetailPanel();

  await app.viewer.personThumbnail('Bob').click();

  await expect(page).toHaveURL(
    (url) => url.pathname === '/photos' && url.searchParams.get('people') === `person:${bob.id}`,
  );
  const oldestMonth = yearMonthOf(bobAssets.at(-1)!);
  await app.timeline.scrubber(oldestMonth).click({ force: true });
  await expect.poll(() => app.timeline.renderedMonths()).toContain(oldestMonth);
});
