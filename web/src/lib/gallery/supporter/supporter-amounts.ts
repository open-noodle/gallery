// Amounts and supporter time (specs/2026-12-21-supporter-program-design.md, "Amounts"). Mirrors
// server/src/gallery/utils/supporter-key.ts monthsFor; the server and the checkout always recompute it.

export const AMOUNTS = [5, 10, 30, 50, 100] as const;
export const DEFAULT_AMOUNT = 10;
export const MIN_AMOUNT = 3;
export const MAX_AMOUNT = 1000;

export const monthsFor = (amount: number) => {
  if (amount < 5) {
    return 0;
  }
  return amount < 50 ? Math.floor(amount / 5) : Math.floor((amount * 12) / 50);
};

/** Calendar months on a YYYY-MM-DD day, the day clamped to the end of a shorter month. */
export const addMonths = (day: string, months: number) => {
  const [year, month, date] = day.split('-').map(Number);
  const lastDay = new Date(Date.UTC(year, month - 1 + months + 1, 0)).getUTCDate();
  return new Date(Date.UTC(year, month - 1 + months, Math.min(date, lastDay))).toISOString().slice(0, 10);
};

export const readKeyFromHash = (hash: string) => new URLSearchParams(hash.replace(/^#/, '')).get('key');

export const formatSupporterDay = (day: string, locale: string | undefined) =>
  new Date(`${day}T00:00:00Z`).toLocaleDateString(locale, {
    day: 'numeric',
    month: 'long',
    year: 'numeric',
    timeZone: 'UTC',
  });

export const formatNames = (names: string[], locale: string | undefined) =>
  new Intl.ListFormat(locale, { style: 'long', type: 'conjunction' }).format(names);

/** sessionStorage slot for a key from the URL fragment, kept until it is redeemed (survives a sign-in redirect). */
export const PENDING_KEY = 'gallery-supporter-pending-key';
