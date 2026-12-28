import type { Rect } from './zoom-geometry';

/** What is on screen in one view, by what it stands for, measured from the top left corner of the view. */
export type Sighting = {
  view: { width: number; height: number };
  /** Where the photos or cards start, below the memories. */
  contentTop: number;
  photos: Map<string, Rect>;
  periods: { year: number; month?: number; rect: Rect }[];
  /** What the first row on screen belongs to. */
  date?: { year: number; month?: number };
};

type Point = { x: number; y: number };

export const contains = ({ left, top, width, height }: Rect, { x, y }: Point) =>
  x >= left && x <= left + width && y >= top && y <= top + height;

export const look = (view: HTMLElement, date: Sighting['date']): Sighting => {
  const origin = view.getBoundingClientRect();
  const seen = (element: Element): Rect | undefined => {
    const { left, top, width, height } = element.getBoundingClientRect();
    const rect = { left: left - origin.left, top: top - origin.top, width, height };
    return width > 0 && height > 0 && rect.top < origin.height && rect.top + height > 0 ? rect : undefined;
  };

  const photos = new Map<string, Rect>();
  for (const element of view.querySelectorAll<HTMLElement>('[data-asset], [data-photo-id]')) {
    const rect = seen(element);
    const id = element.dataset.asset ?? element.dataset.photoId;
    if (rect && id) {
      photos.set(id, rect);
    }
  }
  const periods: Sighting['periods'] = [];
  for (const element of view.querySelectorAll<HTMLElement>('[data-period-year]')) {
    const rect = seen(element);
    if (!rect) {
      continue;
    }
    const { periodYear, periodMonth } = element.dataset;
    periods.push({ year: Number(periodYear), month: periodMonth ? Number(periodMonth) : undefined, rect });
  }
  const strip = view.querySelector('[data-testid="timeline-top-section"]')?.getBoundingClientRect();
  return {
    view: { width: view.clientWidth, height: view.clientHeight },
    contentTop: strip ? Math.min(origin.height, Math.max(0, strip.bottom - origin.top)) : 0,
    photos,
    periods,
    date,
  };
};

export const nearestToMiddle = (ids: string[], { photos, view }: Sighting) => {
  const distance = (id: string) => {
    const { left, top, width, height } = photos.get(id)!;
    return Math.hypot(left + width / 2 - view.width / 2, top + height / 2 - view.height / 2);
  };
  let best: string | undefined;
  for (const id of ids) {
    if (best === undefined || distance(id) < distance(best)) {
      best = id;
    }
  }
  return best;
};

/**
The same thing in both views: the photo that was clicked, else a photo both show, else the card of the period the
nearer view opened at and the start of what that view shows. `held` is a photo that was kept in place.
*/
export const findAnchor = (
  farther: Sighting,
  nearer: Sighting,
  click?: Point,
  held?: string,
): { near: Rect; deep: Rect; photo: boolean } => {
  const shared = [...farther.photos.keys()].filter((id) => nearer.photos.has(id));
  const clicked = click && shared.find((id) => contains(farther.photos.get(id)!, click));
  const clickedPeriod = click && farther.periods.find(({ rect }) => contains(rect, click));
  const kept = held && shared.includes(held) ? held : undefined;
  const photo = kept ?? clicked ?? (clickedPeriod ? undefined : nearestToMiddle(shared, nearer));
  if (photo) {
    return { near: farther.photos.get(photo)!, deep: nearer.photos.get(photo)!, photo: true };
  }

  const { date, view, contentTop } = nearer;
  const period =
    clickedPeriod ??
    farther.periods.find(
      ({ year, month }) =>
        date?.year === year && (month === undefined || date.month === undefined || month === date.month),
    ) ??
    farther.periods[0];
  const near = period?.rect ?? {
    left: view.width * 0.2,
    top: contentTop + (view.height - contentTop) * 0.2,
    width: view.width * 0.6,
    height: (view.height - contentTop) * 0.6,
  };
  const height = Math.min(view.height - contentTop, (near.height * view.width) / near.width);
  return { near, deep: { left: 0, top: contentTop, width: view.width, height: Math.max(1, height) }, photo: false };
};
