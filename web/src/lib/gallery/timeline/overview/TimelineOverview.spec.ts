import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import TimelineOverview from './TimelineOverview.svelte';
import { layoutOverview, type OverviewGrouping } from './overview-layout';
import type { OverviewPeriod } from './overview-period';
import { overviewSize } from './overview-size.svelte';

const photo = (id: string, date: string) => ({ id, date, ratio: 1.5, thumbhash: null, isVideo: false });

const month = (year: number, month: number, days: number[]): OverviewPeriod => {
  const key = `${year}-${String(month).padStart(2, '0')}`;
  return {
    grouping: 'month',
    viewId: `month:${key}`,
    timeBucket: `${key}-01`,
    date: { year, month },
    count: days.length,
    photos: days.map((day) => photo(`${key}-${day}`, `${key}-${String(day).padStart(2, '0')}`)),
    places: ['Rome'],
  };
};
const year = (value: number, months: number[]): OverviewPeriod => ({
  grouping: 'year',
  viewId: `year:${value}`,
  timeBucket: `${value}-01-01`,
  date: { year: value },
  count: 10,
  photos: [photo(String(value), `${value}-01-01`)],
  places: ['Berlin'],
  months: months.map((month) => ({ month, count: month })),
});

const setup = async (grouping: OverviewGrouping, periods: OverviewPeriod[], width = 1000, columns = 1, props = {}) => {
  const onActivate = vi.fn();
  const layout = layoutOverview(grouping, periods, width, columns);
  await render(TimelineOverview, { grouping, periods, layout, width, onActivate, ...props });
  return onActivate;
};
const titles = () =>
  page
    .getByTestId('timeline-bucket-card-title')
    .elements()
    .map((element) => element.textContent);

describe('TimelineOverview', () => {
  beforeEach(() => overviewSize.reset());

  it('names the year on a month only where it has a row to itself', async () => {
    await setup('month', [month(2024, 8, [1, 2, 3])]);
    await expect.element(page.getByRole('heading', { name: '2024' })).toBeInTheDocument();
    expect(titles()).toEqual(['August 2024']);
  });

  it('asks for the photos of the cards on screen, and not at every step of a fast scroll', async () => {
    const periods = Array.from({ length: 12 }, (_, index) => month(2024, 12 - index, [1]));
    const layout = layoutOverview('month', periods, 1000, 1);
    const onVisible = vi.fn();
    const props = { grouping: 'month' as const, periods, layout, width: 1000, onVisible };
    const at = (top: number) => ({ top, bottom: top + 100 });
    const { rerender } = await render(TimelineOverview, { ...props, window: at(0) });
    const last = layout.height - 100;
    for (let step = 1; step <= 5; step++) {
      await rerender({ window: at((last * step) / 5) });
    }
    expect(onVisible.mock.calls.length).toBeLessThan(5);
    await expect.poll(() => onVisible.mock.lastCall![0].at(-1)).toBe(periods.at(-1));
  });

  it('leaves the year to the heading in grids', async () => {
    await setup('month', [month(2024, 8, [1]), month(2024, 7, [1])], 1000, 2);
    expect(titles()).toEqual(['August', 'July']);
  });

  it('shortens all months alike once the longest name does not fit', async () => {
    await setup('month', [month(2024, 9, [1]), month(2024, 5, [1]), month(2024, 1, [1])], 420, 3);
    expect(titles()).toEqual(['Sep', 'May', 'Jan']);
  });

  it('shows the photos from the first day to the last, each with its day', async () => {
    await setup('month', [month(2024, 8, [2, 9, 17, 30])]);
    const days = page.getByTestId('overview-photo').elements();
    expect(days.map((element) => (element as HTMLElement).dataset.photoId)).toEqual([
      '2024-08-2',
      '2024-08-9',
      '2024-08-17',
      '2024-08-30',
    ]);
    expect(days[2]).toHaveAccessibleName('August 17, 2024');
  });

  it('lets the last photo of a quiet month melt into the row', async () => {
    await setup('month', [month(2024, 8, [2]), month(2024, 7, [1, 2, 3, 4, 5, 6, 7, 8])]);
    expect(page.getByTestId('overview-glow').elements()).toHaveLength(1);
  });

  it('opens a photo, and the month from its name', async () => {
    const onActivate = await setup('month', [month(2024, 8, [2, 9, 17, 30])]);
    await userEvent.click(page.getByTestId('overview-photo').nth(2));
    await userEvent.click(page.getByTestId('timeline-bucket-card-title'));
    expect(onActivate.mock.calls).toEqual([
      [{ grouping: 'month', date: { year: 2024, month: 8 }, assetId: '2024-08-17' }],
      [{ grouping: 'month', date: { year: 2024, month: 8 }, assetId: undefined }],
    ]);
  });

  it('opens a year from its card, and one of its months from a bar', async () => {
    const onActivate = await setup('year', [year(2024, [3, 8])], 400);
    // Dispatched: without the app's styles the parts of the card do not lie over each other.
    (page.getByTestId('timeline-bucket-card-open').element() as HTMLElement).click();
    (page.getByRole('button', { name: /^August 2024/ }).element() as HTMLElement).click();
    expect(onActivate.mock.calls).toEqual([
      [{ grouping: 'year', date: { year: 2024, month: undefined } }],
      [{ grouping: 'year', date: { year: 2024, month: 8 } }],
    ]);
    expect(page.getByTestId(/^overview-bar-/).elements()).toHaveLength(2);
  });

  it('is off while photos are being selected', async () => {
    const onActivate = await setup('month', [month(2024, 8, [2])], 1000, 1, { disabled: true });
    (page.getByTestId('timeline-bucket-card-title').element() as HTMLElement).click();
    expect(page.getByTestId('timeline-bucket-card-open').element()).toBeDisabled();
    expect(onActivate).not.toHaveBeenCalled();
  });

  it('draws, and asks photos for, only what is near the window', async () => {
    const months = Array.from({ length: 120 }, (_, index) =>
      month(2024 - Math.floor(index / 12), 12 - (index % 12), [1]),
    );
    const onVisible = vi.fn();
    await setup('month', months, 1000, 1, { window: { top: 0, bottom: 800 }, onVisible });
    const drawn = page.getByTestId('timeline-bucket-card').elements().length;
    expect(drawn).toBeGreaterThan(3);
    expect(drawn).toBeLessThan(15);
    expect(onVisible.mock.calls[0][0]).toHaveLength(drawn);
  });

  it('keeps track of the scrolling itself when it is not given a window, with a place for every card', async () => {
    const months = Array.from({ length: 120 }, (_, index) =>
      month(2024 - Math.floor(index / 12), 12 - (index % 12), [1]),
    );
    const layout = layoutOverview('month', months, 1000, 1);
    const scroller = document.createElement('div');
    scroller.style.cssText = 'position: relative; height: 400px; overflow-y: auto';
    document.body.append(scroller);
    onTestFinished(() => scroller.remove());
    await render(
      TimelineOverview,
      { grouping: 'month', periods: months, layout, width: 1000 },
      { baseElement: scroller },
    );
    const root = page.getByTestId('timeline-representative-buckets').element() as HTMLElement;
    root.style.position = 'absolute';
    const cards = () => page.getByTestId('timeline-bucket-card').elements().length;
    const isDrawn = ({ timeBucket }: OverviewPeriod) =>
      page.getByTestId(`timeline-bucket-shell-${timeBucket}`).element().children.length > 0;

    expect(page.getByTestId(/^timeline-bucket-shell-/).elements()).toHaveLength(120);
    expect(cards()).toBeLessThan(20);
    expect(isDrawn(months[0])).toBe(true);
    expect(isDrawn(months[119])).toBe(false);

    scroller.scrollTop = scroller.scrollHeight;
    await expect.poll(() => isDrawn(months[119])).toBe(true);
    expect(isDrawn(months[0])).toBe(false);
    expect(cards()).toBeLessThan(20);
  });

  it('changes the size with Ctrl and the wheel, and leaves plain scrolling alone', async () => {
    await setup('month', [month(2024, 8, [2])]);
    const element = page.getByTestId('timeline-representative-buckets').element();
    const wheel = (ctrlKey: boolean) => {
      const event = new WheelEvent('wheel', { deltaY: 40, ctrlKey, bubbles: true, cancelable: true });
      element.dispatchEvent(event);
      return event.defaultPrevented;
    };
    expect(wheel(false)).toBe(false);
    expect(overviewSize.columns('month')).toBe(1);
    expect(wheel(true)).toBe(true);
    expect(overviewSize.columns('month')).toBe(2);
  });
});
