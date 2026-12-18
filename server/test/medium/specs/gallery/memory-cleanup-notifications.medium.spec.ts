/**
New memory, cleanup reminder and retention, end to end (specs/2026-12-14-mobile-notifications-design.md, slice 3): the
real NotificationProducerService job handlers over the real repositories and database, with devices and preferences
set through NotificationSettingsService and the rows read back through upstream's NotificationService the way the web
bell and the phones read them. Only the queue, the socket and the event bus are mocked. The clock is moved with fake
timers (Date only); every day below is a UTC day.
*/
import { Kysely } from 'kysely';
import {
  AssetVisibility,
  MemoryType,
  NotificationDevicePermission,
  NotificationDevicePlatform,
  NotificationLevel,
  NotificationType,
  UserMetadataKey,
} from 'src/enum.js';
import { CleanupRepository } from 'src/gallery/repositories/cleanup.repository.js';
import { NotificationProducerRepository } from 'src/gallery/repositories/notification-producer.repository.js';
import { NotificationSettingsRepository } from 'src/gallery/repositories/notification-settings.repository.js';
import { NotificationProducerService } from 'src/gallery/services/notification-producer.service.js';
import { NotificationSettingsService } from 'src/gallery/services/notification-settings.service.js';
import { AssetRepository } from 'src/repositories/asset.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { EventRepository } from 'src/repositories/event.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MemoryRepository } from 'src/repositories/memory.repository.js';
import { NotificationRepository } from 'src/repositories/notification.repository.js';
import { ResourceRepository } from 'src/repositories/resource.repository.js';
import { SessionRepository } from 'src/repositories/session.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { UserRepository } from 'src/repositories/user.repository.js';
import { WebsocketRepository } from 'src/repositories/websocket.repository.js';
import { DB } from 'src/schema/index.js';
import { NotificationService } from 'src/services/notification.service.js';
import { MediumTestContext, newMediumService } from 'test/medium.factory.js';
import { factory } from 'test/small.factory.js';
import { getKyselyDB } from 'test/utils.js';

let defaultDatabase: Kysely<DB>;

beforeAll(async () => {
  defaultDatabase = await getKyselyDB();
});

afterAll(async () => {
  await defaultDatabase.destroy();
});

afterEach(() => {
  vi.useRealTimers();
});

const setup = () => {
  const { sut, ctx } = newMediumService(NotificationProducerService, {
    database: defaultDatabase,
    real: [
      AssetRepository,
      CleanupRepository,
      ConfigRepository,
      DatabaseRepository,
      MemoryRepository,
      NotificationProducerRepository,
      NotificationRepository,
      NotificationSettingsRepository,
      SessionRepository,
      SystemMetadataRepository,
      UserRepository,
    ],
    mock: [ResourceRepository, EventRepository, JobRepository, LoggingRepository, WebsocketRepository],
  });
  return {
    sut,
    ctx,
    settings: ctx.getService(NotificationSettingsService),
    notifications: ctx.getService(NotificationService),
  };
};

type Ctx = ReturnType<typeof setup>['ctx'];
type Person = { id: string; email: string; name: string; sessionId?: string };

const DAY_MS = 24 * 60 * 60 * 1000;
/** UTC midnight of the real today: device check-ins carry the database's real now(), so test days stay close to it. */
const today = new Date(new Date().toISOString().slice(0, 10) + 'T00:00:00.000Z');
const dayStart = (offset: number) => new Date(today.getTime() + offset * DAY_MS);
const dayEnd = (offset: number) => new Date(dayStart(offset + 1).getTime() - 1);

/** Runs the clock at 03:00 UTC of the day, when the nightly jobs have run. */
const onDay = (offset: number) => {
  vi.useFakeTimers({ toFake: ['Date'] });
  vi.setSystemTime(new Date(dayStart(offset).getTime() + 3 * 60 * 60 * 1000));
};

const authOf = (person: Person) =>
  factory.auth({
    user: { id: person.id, email: person.email, name: person.name },
    ...(person.sessionId && { session: { id: person.sessionId } }),
  });

/** A user whose phone checked in through NotificationSettingsService (allowed unless said otherwise), or none. */
const newPerson = async (
  ctx: Ctx,
  settings: NotificationSettingsService,
  { phone = NotificationDevicePermission.Allowed as NotificationDevicePermission | null, values = {} } = {},
): Promise<Person> => {
  const { user } = await ctx.newUser();
  const person: Person = { id: user.id, email: user.email, name: user.name };
  if (phone) {
    const { session } = await ctx.newSession({ userId: user.id });
    person.sessionId = session.id as string;
    await settings.checkIn(authOf(person), { platform: NotificationDevicePlatform.Android, permission: phone });
  }
  if (Object.keys(values).length > 0) {
    await settings.updatePreferences(authOf(person), { values });
  }
  return person;
};

let assetsMade = 0;

/** Timeline assets taken a day apart, so no two of them make a burst. */
const newAssets = async (ctx: MediumTestContext, owner: Person, count: number) => {
  const ids: string[] = [];
  for (let i = 0; i < count; i++) {
    const takenAt = new Date(Date.UTC(2010, 0, 1) + ++assetsMade * DAY_MS);
    const { asset } = await ctx.newAsset({
      ownerId: owner.id,
      visibility: AssetVisibility.Timeline,
      localDateTime: takenAt,
      fileCreatedAt: takenAt,
    });
    ids.push(asset.id);
  }
  return ids;
};

/** An on-this-day memory of `years` years back, showing on day `offset` only, with `assets` photos. */
const newOnThisDay = async (ctx: Ctx, owner: Person, offset: number, { assets = 3, years = 4 } = {}) => {
  const year = dayStart(offset).getUTCFullYear() - years;
  const memoryAt = new Date(dayStart(offset));
  memoryAt.setUTCFullYear(year);
  const { memory } = await ctx.newMemory({
    ownerId: owner.id,
    type: MemoryType.OnThisDay,
    data: { year },
    memoryAt,
    showAt: dayStart(offset),
    hideAt: dayEnd(offset),
  });
  for (const assetId of await newAssets(ctx, owner, assets)) {
    await ctx.newMemoryAsset({ memoryId: memory.id!, assetId });
  }
  return memory.id!;
};

const newScreenshots = async (ctx: Ctx, owner: Person, count: number) => {
  for (const assetId of await newAssets(ctx, owner, count)) {
    await ctx.database
      .insertInto('asset_quality')
      .values({ assetId, ownerId: owner.id, isScreenshot: true, version: 1, screenshotVersion: 1 } as any)
      .execute();
  }
};

const unread = (notifications: NotificationService, person: Person) =>
  notifications.search(authOf(person), { unread: true, type: NotificationType.Custom });

const allRows = (ctx: Ctx, person: Person) =>
  ctx.database.selectFrom('notification').selectAll().where('userId', '=', person.id).orderBy('createdAt').execute();

const galleryOf = (row: { data?: unknown }) => (row.data as { gallery: Record<string, any> }).gallery;

const stateOf = (ctx: Ctx, person: Person, kind: string) =>
  ctx.database
    .selectFrom('notification_state')
    .selectAll()
    .where('userId', '=', person.id)
    .where('kind', '=', kind)
    .executeTakeFirst();

describe('memory notifications (medium)', () => {
  it('daily: one row on each day with a memory showing, none on a day without, readable in the bell', async () => {
    const { sut, ctx, settings, notifications } = setup();
    const dina = await newPerson(ctx, settings, { values: { memory: 'daily' } });
    const first = await newOnThisDay(ctx, dina, 0, { assets: 3, years: 4 });
    const third = await newOnThisDay(ctx, dina, 2, { assets: 2, years: 1 });

    for (const offset of [0, 1, 2]) {
      onDay(offset);
      await sut.handleMemoryNotify();
    }
    vi.useRealTimers();

    const rows = await unread(notifications, dina);
    expect(rows.map((row) => galleryOf(row).memoryId)).toEqual([third, first]);
    const firstRow = rows[1];
    expect(firstRow).toMatchObject({
      type: NotificationType.Custom,
      level: NotificationLevel.Info,
      title: '4 years ago today: 3 photos',
    });
    expect(firstRow.data).toEqual({
      gallery: {
        v: 1,
        kind: 'memory',
        memoryId: first,
        memoryType: 'on_this_day',
        showAt: dayStart(0).toISOString(),
        hideAt: dayEnd(0).toISOString(),
        yearsAgo: 4,
        assetCount: 3,
        expiresAt: dayEnd(0).toISOString(),
      },
    });
    expect(ctx.getMock(WebsocketRepository).clientSend).toHaveBeenCalledWith(
      'on_notification',
      dina.id,
      expect.objectContaining({ id: firstRow.id }),
    );
    await expect(stateOf(ctx, dina, 'memory')).resolves.toMatchObject({ watermark: dayStart(2) });
  });

  it('weekly (the default): the first day with a memory, then nothing until the first qualifying day 7 days on', async () => {
    const { sut, ctx, settings } = setup();
    const erik = await newPerson(ctx, settings);
    const memories = new Map<number, string>();
    for (const offset of [0, 3, 6, 8, 10]) {
      memories.set(offset, await newOnThisDay(ctx, erik, offset));
    }

    for (let offset = 0; offset <= 10; offset++) {
      onDay(offset);
      await sut.handleMemoryNotify();
    }
    vi.useRealTimers();

    // Day 7 has no memory, so the second row waits for day 8.
    const rows = await allRows(ctx, erik);
    expect(rows.map((row) => galleryOf(row).memoryId)).toEqual([memories.get(0), memories.get(8)]);
    await expect(stateOf(ctx, erik, 'memory')).resolves.toMatchObject({ watermark: dayStart(8) });
  });

  it("names the day's richest memory: the most photos, then the most years back", async () => {
    const { sut, ctx, settings } = setup();
    const fay = await newPerson(ctx, settings);
    await newOnThisDay(ctx, fay, 0, { assets: 2, years: 20 });
    await newOnThisDay(ctx, fay, 0, { assets: 4, years: 2 });
    const richest = await newOnThisDay(ctx, fay, 0, { assets: 4, years: 9 });

    onDay(0);
    await sut.handleMemoryNotify();
    vi.useRealTimers();

    const rows = await allRows(ctx, fay);
    expect(rows).toHaveLength(1);
    expect(galleryOf(rows[0])).toMatchObject({ memoryId: richest, assetCount: 4, yearsAgo: 9 });
  });

  it('running the job twice on one day writes one row', async () => {
    const { sut, ctx, settings } = setup();
    const gus = await newPerson(ctx, settings, { values: { memory: 'daily' } });
    await newOnThisDay(ctx, gus, 0);

    onDay(0);
    await Promise.all([sut.handleMemoryNotify(), sut.handleMemoryNotify()]);
    await sut.handleMemoryNotify();
    vi.useRealTimers();

    await expect(allRows(ctx, gus)).resolves.toHaveLength(1);
  });

  it('a birthday memory, shown three days early, is announced once and never says "today"', async () => {
    const { sut, ctx, settings, notifications } = setup();
    const hana = await newPerson(ctx, settings, { values: { memory: 'daily' } });
    const { memory } = await ctx.newMemory({
      ownerId: hana.id,
      type: MemoryType.Birthday,
      data: { personId: hana.id, personName: 'Anna', year: 1990 },
      memoryAt: dayStart(3),
      showAt: dayStart(0),
      hideAt: dayEnd(3),
    });
    for (const assetId of await newAssets(ctx, hana, 2)) {
      await ctx.newMemoryAsset({ memoryId: memory.id!, assetId });
    }

    for (const offset of [0, 1, 2, 3]) {
      onDay(offset);
      await sut.handleMemoryNotify();
    }
    vi.useRealTimers();

    const rows = await unread(notifications, hana);
    expect(rows).toHaveLength(1);
    expect(rows[0].title).toBe('A birthday is coming up: 2 photos to look back on');
    expect(rows[0].title).not.toMatch(/today/i);
    expect(galleryOf(rows[0])).toEqual({
      v: 1,
      kind: 'memory',
      memoryId: memory.id,
      memoryType: 'birthday',
      showAt: dayStart(0).toISOString(),
      hideAt: dayEnd(3).toISOString(),
      assetCount: 2,
      expiresAt: dayEnd(3).toISOString(),
    });
  });

  it('writes nothing for a user with the kind off, without an eligible phone, or with memories turned off', async () => {
    const { sut, ctx, settings } = setup();
    const off = await newPerson(ctx, settings, { values: { memory: 'off' } });
    const webOnly = await newPerson(ctx, settings, { phone: null });
    const denied = await newPerson(ctx, settings, { phone: NotificationDevicePermission.Denied });
    const noMemories = await newPerson(ctx, settings);
    await ctx.get(UserRepository).upsertMetadata(noMemories.id, {
      key: UserMetadataKey.Preferences,
      value: { memories: { enabled: false } },
    });
    const signedOut = await newPerson(ctx, settings);
    await ctx.get(SessionRepository).delete(signedOut.sessionId!);
    for (const person of [off, webOnly, denied, noMemories, signedOut]) {
      await newOnThisDay(ctx, person, 0);
    }

    onDay(0);
    await sut.handleMemoryNotify();
    vi.useRealTimers();

    for (const person of [off, webOnly, denied, noMemories, signedOut]) {
      await expect(allRows(ctx, person)).resolves.toEqual([]);
    }
  });

  it('skips a memory whose photos are all trashed or archived', async () => {
    const { sut, ctx, settings } = setup();
    const ivy = await newPerson(ctx, settings);
    const memoryId = await newOnThisDay(ctx, ivy, 0, { assets: 2 });
    const assetIds = await ctx.database
      .selectFrom('memory_asset')
      .select('assetId')
      .where('memoriesId', '=', memoryId)
      .execute();
    await ctx.database
      .updateTable('asset')
      .set({ deletedAt: new Date() })
      .where('id', '=', assetIds[0].assetId)
      .execute();
    await ctx.database
      .updateTable('asset')
      .set({ visibility: AssetVisibility.Archive })
      .where('id', '=', assetIds[1].assetId)
      .execute();

    onDay(0);
    await sut.handleMemoryNotify();
    vi.useRealTimers();

    await expect(allRows(ctx, ivy)).resolves.toEqual([]);
  });
});

describe('cleanup notifications (medium)', () => {
  it('records a baseline first, reminds once on growth, says nothing without growth, and a new reminder reads the old one', async () => {
    const { sut, ctx, settings, notifications } = setup();
    const jo = await newPerson(ctx, settings, { values: { cleanup: 'on' } });
    await newScreenshots(ctx, jo, 2);

    onDay(0);
    await sut.handleCleanupNotify();
    await expect(allRows(ctx, jo)).resolves.toEqual([]);
    const baseline = await stateOf(ctx, jo, 'cleanup');
    expect(baseline?.data).toMatchObject({ counts: { screenshots: 2 } });
    expect(baseline?.watermark).toBeNull();

    await newScreenshots(ctx, jo, 3);
    onDay(1);
    await sut.handleCleanupNotify();
    // A second run on the same day after more growth waits for tomorrow.
    await newScreenshots(ctx, jo, 1);
    await sut.handleCleanupNotify();

    let rows = await unread(notifications, jo);
    expect(rows).toHaveLength(1);
    expect(rows[0]).toMatchObject({ type: NotificationType.Custom, title: '3 new photos to tidy up' });
    expect(rows[0].data).toEqual({ gallery: { v: 1, kind: 'cleanup', newCount: 3, queues: { screenshots: 3 } } });
    expect(ctx.getMock(WebsocketRepository).clientSend).toHaveBeenCalledWith(
      'on_notification',
      jo.id,
      expect.objectContaining({ id: rows[0].id }),
    );
    const firstId = rows[0].id;

    // Day 2: the one screenshot from day 1 is new since the reminder.
    onDay(2);
    await sut.handleCleanupNotify();
    // Day 3: nothing grew.
    onDay(3);
    await sut.handleCleanupNotify();
    vi.useRealTimers();

    rows = await unread(notifications, jo);
    expect(rows).toHaveLength(1);
    expect(rows[0].id).not.toBe(firstId);
    expect(rows[0].data).toEqual({ gallery: { v: 1, kind: 'cleanup', newCount: 1, queues: { screenshots: 1 } } });
    const all = await allRows(ctx, jo);
    expect(all).toHaveLength(2);
    expect(all.find((row) => row.id === firstId)?.readAt).not.toBeNull();
  });

  it('writes nothing for a user with the kind off (the default) or without an eligible phone', async () => {
    const { sut, ctx, settings } = setup();
    const byDefault = await newPerson(ctx, settings);
    const webOnly = await newPerson(ctx, settings, { phone: null, values: { cleanup: 'on' } });
    for (const offset of [0, 1]) {
      for (const person of [byDefault, webOnly]) {
        await newScreenshots(ctx, person, 2);
      }
      onDay(offset);
      await sut.handleCleanupNotify();
    }
    vi.useRealTimers();

    for (const person of [byDefault, webOnly]) {
      await expect(allRows(ctx, person)).resolves.toEqual([]);
      await expect(stateOf(ctx, person, 'cleanup')).resolves.toBeUndefined();
    }
  });
});

const gallery = (extra: Record<string, unknown> = {}) => ({
  gallery: { v: 1, kind: 'cleanup', newCount: 1, ...extra },
});

describe('notification retention (medium)', () => {
  it('deletes read and expired Gallery rows and never touches upstream rows', async () => {
    const { sut, ctx } = setup();
    const { user } = await ctx.newUser();
    const now = Date.now();
    const ago = (days: number) => new Date(now - days * DAY_MS);
    const insert = (title: string, values: Record<string, unknown>) =>
      ctx.database
        .insertInto('notification')
        .values({
          userId: user.id,
          type: NotificationType.Custom,
          level: NotificationLevel.Info,
          title,
          ...values,
        } as any)
        .execute();

    await insert('read 8 days ago', { data: gallery(), readAt: ago(8) });
    await insert('read 6 days ago', { data: gallery(), readAt: ago(6) });
    await insert('unread, expired', { data: gallery({ expiresAt: ago(1).toISOString() }) });
    await insert('unread, expires tomorrow', { data: gallery({ expiresAt: ago(-1).toISOString() }) });
    await insert('unread, 31 days old', { data: gallery(), createdAt: ago(31) });
    await insert('unread, 29 days old', { data: gallery(), createdAt: ago(29) });
    await insert('unread, unparseable expiry', { data: gallery({ expiresAt: 'soon' }) });
    // Upstream stores its data as a JSON string; the bell's own rows are never Gallery's to delete.
    await insert('upstream read 8 days ago', { data: JSON.stringify({ albumId: 'x' }), readAt: ago(8) });
    await insert('upstream unread 31 days old', { data: JSON.stringify({ albumId: 'x' }), createdAt: ago(31) });
    await insert('upstream without data', { data: null, readAt: ago(40) });
    await insert('upstream object data', { data: { gallery: 'not ours' }, readAt: ago(40) });

    await sut.handleNotificationRetention();

    const left = await ctx.database
      .selectFrom('notification')
      .select('title')
      .where('userId', '=', user.id)
      .orderBy('title')
      .execute();
    expect(left.map(({ title }) => title)).toEqual([
      'read 6 days ago',
      'unread, 29 days old',
      'unread, expires tomorrow',
      'unread, unparseable expiry',
      'upstream object data',
      'upstream read 8 days ago',
      'upstream unread 31 days old',
      'upstream without data',
    ]);
  });
});
