import type { OverviewGrouping } from './overview-layout';

export type OverviewDate = { year: number; month?: number };

const utc = ({ year, month = 1 }: OverviewDate) => {
  const date = new Date(Date.UTC(2000, month - 1, 1));
  date.setUTCFullYear(year);
  return date;
};

const format = (locale: string, options: Intl.DateTimeFormatOptions) => {
  try {
    return new Intl.DateTimeFormat(locale, { ...options, timeZone: 'UTC' });
  } catch {
    return new Intl.DateTimeFormat('en', { ...options, timeZone: 'UTC' });
  }
};

export type MonthNameStyle = 'long' | 'short' | 'narrow';

export const monthNames = (locale: string, style: MonthNameStyle) => {
  const formatter = format(locale, { month: style });
  return Array.from({ length: 12 }, (_, month) => formatter.format(Date.UTC(2023, month, 1)));
};

/** "August 2023" in pieces, for the year to be set lighter than the month. */
export const monthWithYear = (locale: string, date: OverviewDate) =>
  format(locale, { month: 'long', year: 'numeric' })
    .formatToParts(utc(date))
    .map(({ type, value }) => ({ value, light: type === 'year' }));

export const periodName = (locale: string, grouping: OverviewGrouping, date: OverviewDate) =>
  grouping === 'year' ? String(date.year) : format(locale, { month: 'long', year: 'numeric' }).format(utc(date));

export const weekday = (locale: string, date: string) => format(locale, { weekday: 'short' }).format(new Date(date));

export const dayName = (locale: string, date: string) =>
  format(locale, { day: 'numeric', month: 'long', year: 'numeric' }).format(new Date(date));

let pen: CanvasRenderingContext2D | null | undefined;

/** Whether `text` fits, measured in the app's own font. */
export const fits = (text: string, font: string, width: number) => {
  pen ??= document.createElement('canvas').getContext('2d');
  if (!pen) {
    return true;
  }
  // eslint-disable-next-line tscompat/tscompat -- supported since Safari 3.1; the check misreads its data
  pen.font = `${font} ${getComputedStyle(document.body).fontFamily}`;
  return pen.measureText(text).width <= width - 2;
};
