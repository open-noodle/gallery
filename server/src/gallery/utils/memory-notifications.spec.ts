import { MemoryType, NotificationLevel, NotificationType } from 'src/enum.js';
import {
  MEMORY_WEEKLY_SPACING_DAYS,
  isMemoryNotificationDue,
  memoryNotification,
  newMemoriesSince,
  pickRichestMemory,
  type MemoryCandidate,
} from 'src/gallery/utils/memory-notifications.js';

// specs/2026-12-14-mobile-notifications-design.md, "Producers" (New memory) and "API contract".
const day = (iso: string) => new Date(`${iso}T00:00:00.000Z`);
const DAY_MS = 24 * 60 * 60 * 1000;

const candidate = (overrides: Partial<MemoryCandidate> = {}): MemoryCandidate => ({
  id: 'memory-1',
  type: MemoryType.OnThisDay,
  data: { year: 2020 },
  isSaved: false,
  memoryAt: new Date('2020-12-14T00:00:00.000Z'),
  showAt: day('2026-12-14'),
  hideAt: new Date('2026-12-14T23:59:59.999Z'),
  assetCount: 5,
  ...overrides,
});

describe('memory notifications', () => {
  describe('isMemoryNotificationDue', () => {
    it('never fires when the kind is off', () => {
      expect(isMemoryNotificationDue('off', day('2026-12-14'), null)).toBe(false);
    });

    it('fires on the first qualifying day when nothing was sent yet', () => {
      expect(isMemoryNotificationDue('daily', day('2026-12-14'), null)).toBe(true);
      expect(isMemoryNotificationDue('weekly', day('2026-12-14'), null)).toBe(true);
    });

    it('daily: once per day, the next day again', () => {
      expect(isMemoryNotificationDue('daily', day('2026-12-14'), day('2026-12-14'))).toBe(false);
      expect(isMemoryNotificationDue('daily', day('2026-12-15'), day('2026-12-14'))).toBe(true);
    });

    it('weekly: not before seven days after the last one, then on any later day', () => {
      expect(MEMORY_WEEKLY_SPACING_DAYS).toBe(7);
      const last = day('2026-12-14');
      for (let offset = 0; offset < 7; offset++) {
        expect(isMemoryNotificationDue('weekly', new Date(last.getTime() + offset * DAY_MS), last)).toBe(false);
      }
      expect(isMemoryNotificationDue('weekly', day('2026-12-21'), last)).toBe(true);
      expect(isMemoryNotificationDue('weekly', day('2026-12-24'), last)).toBe(true);
    });
  });

  describe('newMemoriesSince', () => {
    it('keeps every visible memory when nothing was sent yet', () => {
      const memories = [candidate({ showAt: day('2026-12-11') }), candidate({ id: 'b' })];
      expect(newMemoriesSince(memories, null)).toEqual(memories);
    });

    it('drops memories that were already showing when the last row was written', () => {
      const birthday = candidate({ id: 'birthday', type: MemoryType.Birthday, showAt: day('2026-12-11') });
      const today = candidate({ id: 'today', showAt: day('2026-12-14') });
      expect(newMemoriesSince([birthday, today], day('2026-12-11'))).toEqual([today]);
    });
  });

  describe('pickRichestMemory', () => {
    const today = day('2026-12-14');

    it('is undefined without candidates', () => {
      expect(pickRichestMemory([], today)).toBeUndefined();
    });

    it('names the memory with the most assets', () => {
      const small = candidate({ id: 'a-small', assetCount: 3 });
      const big = candidate({ id: 'z-big', assetCount: 12 });
      expect(pickRichestMemory([small, big], today)?.id).toBe('z-big');
    });

    it('breaks a tie on assets by the most years back', () => {
      const recent = candidate({ id: 'recent', memoryAt: new Date('2024-12-14T00:00:00.000Z'), data: { year: 2024 } });
      const old = candidate({ id: 'old', memoryAt: new Date('2016-12-14T00:00:00.000Z'), data: { year: 2016 } });
      expect(pickRichestMemory([recent, old], today)?.id).toBe('old');
      expect(pickRichestMemory([old, recent], today)?.id).toBe('old');
    });
  });

  describe('memoryNotification', () => {
    const today = day('2026-12-14');

    it('carries the memory, its window and expires when the memory hides', () => {
      const row = memoryNotification({ userId: 'user-1', memory: candidate({ assetCount: 7 }), day: today });
      expect(row).toEqual({
        userId: 'user-1',
        type: NotificationType.Custom,
        level: NotificationLevel.Info,
        title: '6 years ago today: 7 photos',
        description: null,
        data: {
          gallery: {
            v: 1,
            kind: 'memory',
            memoryId: 'memory-1',
            memoryType: 'on_this_day',
            showAt: '2026-12-14T00:00:00.000Z',
            hideAt: '2026-12-14T23:59:59.999Z',
            yearsAgo: 6,
            assetCount: 7,
            expiresAt: '2026-12-14T23:59:59.999Z',
          },
        },
      });
    });

    it('says nothing about "today" for a birthday, which shows three days early', () => {
      const row = memoryNotification({
        userId: 'user-1',
        memory: candidate({
          type: MemoryType.Birthday,
          data: { personId: 'p', personName: 'Anna', year: 1990 },
          memoryAt: day('2026-12-17'),
          showAt: day('2026-12-14'),
          hideAt: new Date('2026-12-17T23:59:59.999Z'),
          assetCount: 1,
        }),
        day: today,
      });
      expect(row.title).toBe('A birthday is coming up: 1 photo to look back on');
      expect(row.title).not.toMatch(/today/i);
      const gallery = (row.data as { gallery: Record<string, unknown> }).gallery;
      expect(gallery.memoryType).toBe('birthday');
      expect(gallery).not.toHaveProperty('yearsAgo');
      expect(gallery.expiresAt).toBe('2026-12-17T23:59:59.999Z');
    });

    it('uses the generic text and no yearsAgo for a rule memory', () => {
      const row = memoryNotification({
        userId: 'user-1',
        memory: candidate({ type: MemoryType.Rule, data: { ruleId: 'recent_trip' } }),
        day: today,
      });
      expect(row.title).toBe('You have new memories to look back on');
      expect((row.data as { gallery: Record<string, unknown> }).gallery).not.toHaveProperty('yearsAgo');
    });

    it('leaves expiresAt out for a memory that never hides', () => {
      const row = memoryNotification({ userId: 'user-1', memory: candidate({ hideAt: null }), day: today });
      const gallery = (row.data as { gallery: Record<string, unknown> }).gallery;
      expect(gallery).not.toHaveProperty('expiresAt');
      expect(gallery.hideAt).toBeNull();
    });
  });
});
