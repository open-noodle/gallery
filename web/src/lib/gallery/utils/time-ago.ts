/** How long ago, in short and in [language]: "10d ago", "10 napja". A time ahead of this clock counts as now. */
export function formatTimeAgo(isoString: string, language: string): string {
  const minutes = Math.max(0, Math.floor((Date.now() - new Date(isoString).getTime()) / 60_000));
  const hours = Math.floor(minutes / 60);
  // -0 is what makes "now" a time in the past.
  const format = new Intl.RelativeTimeFormat(language, { style: 'narrow' });
  if (hours === 0) {
    return format.format(-minutes, 'minute');
  }
  return hours < 24 ? format.format(-hours, 'hour') : format.format(-Math.floor(hours / 24), 'day');
}
