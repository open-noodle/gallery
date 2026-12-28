import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import { photoSize } from '../photo-size.svelte';
import OverviewSizeControl from './OverviewSizeControl.svelte';
import { overviewSize } from './overview-size.svelte';

const show = (props = {}) => render(OverviewSizeControl, { grouping: 'month', ...props });

// How it fits itself to the toolbar needs the app's styles: test/medium/specs/gallery/timeline-grouping.spec.ts.
describe('OverviewSizeControl', () => {
  beforeEach(() => {
    overviewSize.reset();
    overviewSize.width = 1200;
  });

  it('has only buttons beside the grouping pill of a phone', async () => {
    await show({ variant: 'floating' });
    expect(page.getByTestId('overview-size-smaller').query()).not.toBeNull();
    expect(page.getByTestId('overview-size-slider').query()).toBeNull();
  });

  it('steps between one card per row and as many as fit', async () => {
    await show();
    await expect.element(page.getByTestId('overview-size-larger')).toBeDisabled();
    await userEvent.click(page.getByTestId('overview-size-smaller'));
    expect(overviewSize.columns('month')).toBe(2);
    expect(overviewSize.columns('year')).toBe(3);

    overviewSize.set('month', 99);
    expect(overviewSize.columns('month')).toBe(overviewSize.most);
    await expect.element(page.getByTestId('overview-size-smaller')).toBeDisabled();
  });

  it('has larger cards further right on the slider', async () => {
    await show();
    await page.getByTestId('overview-size-slider').fill('1');
    expect(overviewSize.columns('month')).toBe(overviewSize.most);
  });

  it('remembers the choice', () => {
    overviewSize.set('month', 3);
    expect(JSON.parse(localStorage.getItem('gallery-overview-columns')!)).toEqual({ month: 3 });
  });

  it('changes the size of the photos in All', async () => {
    photoSize.fit(1600, false);
    photoSize.reset();
    await show({ grouping: 'day' });
    await userEvent.click(page.getByTestId('overview-size-larger'));
    expect(photoSize.size).toBe(3);
    await page.getByTestId('overview-size-slider').fill('1');
    expect(photoSize.size).toBe(0);
    await expect.element(page.getByTestId('overview-size-smaller')).toBeDisabled();
    photoSize.reset();
  });

  it('stays in the toolbar of All while filters are on, and leaves it in Months', async () => {
    const release = overviewSize.holdFiltered();
    const months = await show();
    expect(page.getByTestId('overview-size-control').query()).toBeNull();
    await months.unmount();
    await show({ grouping: 'day' });
    expect(page.getByTestId('overview-size-control').query()).not.toBeNull();
    release();
  });
});
