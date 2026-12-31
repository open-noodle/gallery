import { render } from 'vitest-browser-svelte';
import FilteredMapNoResults from './FilteredMapNoResults.svelte';

it('says in the language of the app that no photo matches', async () => {
  const screen = await render(FilteredMapNoResults, { controller: { noResults: true } as never });
  await expect.element(screen.getByText('timeline_empty_filtered_title')).toBeVisible();
});
