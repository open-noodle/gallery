import type { Insertable } from 'kysely';
import { MemoryType } from 'src/enum.js';
import { NotificationKind } from 'src/gallery/utils/notification-kinds.js';
import { galleryRow } from 'src/gallery/utils/space-notifications.js';
import type { NotificationTable } from 'src/schema/tables/notification.table.js';

/**
The new-memory producer of specs/2026-12-14-mobile-notifications-design.md ("Producers", "API contract"): when a user
is due a row, which memory it names, and the row. Days are UTC days, as memory generation uses them (showAt is a
calendar date stored as UTC midnight). The notification keys on the day a memory shows, not on the generation run.
*/

/** A weekly user hears about a memory at most once in this many days. */
export const MEMORY_WEEKLY_SPACING_DAYS = 7;

const DAY_MS = 24 * 60 * 60 * 1000;

/** A memory of the user's that shows on the day, with the number of its assets they can see. */
export type MemoryCandidate = {
  id: string;
  type: MemoryType;
  data: unknown;
  isSaved: boolean;
  memoryAt: Date | null;
  showAt: Date;
  hideAt: Date | null;
  assetCount: number;
};

/**
Whether a row may be written on `day` (a UTC midnight), given `watermark`, the day of the last memory row. `daily`:
once a day. `weekly`: the first qualifying day at least seven days after the last row.
*/
export const isMemoryNotificationDue = (frequency: string, day: Date, watermark: Date | null): boolean => {
  if (frequency !== 'daily' && frequency !== 'weekly') {
    return false;
  }
  if (!watermark) {
    return true;
  }
  const spacing = frequency === 'daily' ? 1 : MEMORY_WEEKLY_SPACING_DAYS;
  return day.getTime() >= watermark.getTime() + spacing * DAY_MS;
};

/**
Only memories that started showing after the last row: a birthday memory shows for four days, and the same memory
must not be announced again on each of them.
*/
export const newMemoriesSince = (memories: MemoryCandidate[], watermark: Date | null): MemoryCandidate[] =>
  watermark ? memories.filter((memory) => memory.showAt.getTime() > watermark.getTime()) : memories;

const yearsBack = (memory: MemoryCandidate, day: Date): number =>
  memory.memoryAt ? Math.max(0, day.getUTCFullYear() - memory.memoryAt.getUTCFullYear()) : 0;

/** The day's richest memory: the most assets, then the most years back, then the newest to show, then by id. */
export const pickRichestMemory = (memories: MemoryCandidate[], day: Date): MemoryCandidate | undefined =>
  memories.toSorted(
    (a, b) =>
      b.assetCount - a.assetCount ||
      yearsBack(b, day) - yearsBack(a, day) ||
      b.showAt.getTime() - a.showAt.getTime() ||
      a.id.localeCompare(b.id),
  )[0];

/** "N years ago today" only fits an on-this-day memory, the one kind that is about this calendar day. */
const onThisDayYearsAgo = (memory: MemoryCandidate, day: Date): number | undefined => {
  if (memory.type !== MemoryType.OnThisDay) {
    return undefined;
  }
  const year = (memory.data as { year?: unknown } | null)?.year;
  if (typeof year !== 'number') {
    return undefined;
  }
  const years = day.getUTCFullYear() - year;
  return years > 0 ? years : undefined;
};

const photos = (count: number) => `${count} ${count === 1 ? 'photo' : 'photos'}`;

/** The English fallback title. A birthday memory shows three days before the birthday, so it never says "today". */
const memoryTitle = (memory: MemoryCandidate, yearsAgo: number | undefined) => {
  if (memory.type === MemoryType.Birthday) {
    return `A birthday is coming up: ${photos(memory.assetCount)} to look back on`;
  }
  if (yearsAgo !== undefined) {
    return `${yearsAgo} ${yearsAgo === 1 ? 'year' : 'years'} ago today: ${photos(memory.assetCount)}`;
  }
  return 'You have new memories to look back on';
};

/** The row naming `memory`; it expires when the memory hides. */
export const memoryNotification = ({
  userId,
  memory,
  day,
}: {
  userId: string;
  memory: MemoryCandidate;
  day: Date;
}): Insertable<NotificationTable> => {
  const yearsAgo = onThisDayYearsAgo(memory, day);
  const hideAt = memory.hideAt ? memory.hideAt.toISOString() : null;
  return galleryRow(userId, memoryTitle(memory, yearsAgo), {
    kind: NotificationKind.Memory,
    memoryId: memory.id,
    memoryType: memory.type,
    showAt: memory.showAt.toISOString(),
    hideAt,
    ...(yearsAgo !== undefined && { yearsAgo }),
    assetCount: memory.assetCount,
    ...(hideAt && { expiresAt: hideAt }),
  });
};
