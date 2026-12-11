import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';

// #1386: after a filter change without a reload, the timeline kept its height but rendered no month at all.
// The filter controller wrote its filter state from an `$effect`, which Svelte >= 5.58.1 can leave a keyed
// `{#each}` uncommitted for (sveltejs/svelte 19506). Motion stays on: the month teardown runs its outro.
test.describe('timeline after a filter change', () => {
  test.use({ reducedMotion: 'no-preference' });

  test('renders months after each rating and media type change', async ({ page, data, api }) => {
    data.setPreferences(factory.preferences({ ratings: { enabled: true } }));
    data.addTimeline({ years: 2 });
    api.on({
      getFilterSuggestions: () => ({
        json: {
          cameraMakes: [],
          countries: [],
          hasAssetsInAlbum: false,
          hasAssetsNotInAlbum: false,
          hasFavorites: false,
          hasUnnamedPeople: false,
          mediaTypes: ['IMAGE', 'VIDEO'],
          people: [],
          ratings: [3, 4, 5],
          tags: [],
        },
      }),
    });
    await page.goto(Route.photos());
    const months = page.locator(
      '#virtual-timeline .timeline-month, #virtual-timeline [data-testid="timeline-month-skeleton"]',
    );
    await expect(months.first()).toBeVisible();
    await page.getByTestId('filter-toggle-btn').click();

    const clicks = ['rating-star-4', 'media-type-video', 'rating-star-3', 'media-type-image', 'media-type-all'];
    for (let round = 0; round < 2; round++) {
      for (const testId of clicks) {
        await page.getByTestId(testId).click();
        await expect(months.first(), `months after clicking ${testId} (round ${round + 1})`).toBeVisible({
          timeout: 3000,
        });
      }
    }
  });
});
