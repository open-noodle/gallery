import { useNotifyMessages } from '#lib/gallery/notifications.test-helpers.ts';
import { galleryNotificationRoute, galleryNotificationView } from '#lib/gallery/notifications.ts';
import { test } from '#test/unit/fixtures.ts';
import { NotificationLevel, NotificationType, type NotificationDto } from '@immich/sdk';
import { get } from 'svelte/store';

useNotifyMessages();

const row = (data: NotificationDto['data'], overrides: Partial<NotificationDto> = {}): NotificationDto => ({
  id: 'notification-1',
  createdAt: '2026-12-14T10:00:00.000Z',
  level: NotificationLevel.Info,
  type: NotificationType.Custom,
  title: 'English title from the server',
  description: 'English description from the server',
  data,
  ...overrides,
});

const spaceNewAssets = (overrides: Record<string, unknown> = {}) => ({
  gallery: {
    v: 1,
    kind: 'spaceNewAssets',
    spaceId: 'space-1',
    spaceName: 'Family',
    actorIds: ['user-1'],
    actorNames: ['Anna'],
    actorCount: 1,
    count: 23,
    ...overrides,
  },
});

const spaceInvite = {
  gallery: {
    v: 1,
    kind: 'spaceInvite',
    spaceId: 'space-2',
    spaceName: 'Holidays',
    inviterId: 'user-2',
    inviterName: 'Ben',
  },
};

const memory = (overrides: Record<string, unknown> = {}) => ({
  gallery: {
    v: 1,
    kind: 'memory',
    memoryId: 'memory-1',
    memoryType: 'on_this_day',
    showAt: '2026-12-14T00:00:00.000Z',
    hideAt: '2026-12-15T00:00:00.000Z',
    yearsAgo: 3,
    assetCount: 12,
    ...overrides,
  },
});

const cleanup = { gallery: { v: 1, kind: 'cleanup', newCount: 7, queues: { blurry: 4, screenshots: 3 } } };

const view = (notification: NotificationDto) => get(galleryNotificationView)(notification);

describe('galleryNotificationView', () => {
  test('renders a single-actor space row as the localized sentence', () => {
    expect(view(row(spaceNewAssets()))).toEqual({ title: 'Anna added 23 photos to Family', description: undefined });
  });

  test('renders a space row with several actors through the "and N others" sentence', () => {
    const data = spaceNewAssets({
      actorNames: ['Anna', 'Ben', 'Cleo'],
      actorIds: ['a', 'b', 'c'],
      actorCount: 4,
      count: 1,
    });
    expect(view(row(data)).title).toBe('Anna and 3 others added 1 photo to Family');
  });

  test('renders an invite row', () => {
    expect(view(row(spaceInvite)).title).toBe('Ben invited you to Holidays');
  });

  test('renders a years-ago memory row', () => {
    expect(view(row(memory())).title).toBe('3 years ago today: 12 photos');
  });

  test('renders a birthday memory row without "today"', () => {
    expect(view(row(memory({ memoryType: 'birthday', yearsAgo: undefined, assetCount: 1 }))).title).toBe(
      'A birthday is coming up: 1 photo to look back on',
    );
  });

  test('renders a memory row without yearsAgo with the generic sentence', () => {
    expect(view(row(memory({ memoryType: 'rule', yearsAgo: undefined }))).title).toBe(
      'You have new memories to look back on',
    );
  });

  test('renders a cleanup row', () => {
    expect(view(row(cleanup)).title).toBe('7 new photos to tidy up');
  });

  test.each([
    ['an unknown version', { gallery: { ...spaceInvite.gallery, v: 2 } }],
    ['an unknown kind', { gallery: { v: 1, kind: 'personSuggestion', personId: 'p' } }],
    ['a payload that is not an object', { gallery: 'spaceInvite' }],
    ['a space row missing its space name', spaceNewAssets({ spaceName: undefined })],
    ['a space row with no actor names', spaceNewAssets({ actorNames: [] })],
    ['a space row whose count is a string', spaceNewAssets({ count: '23' })],
    ['an invite row missing the inviter', { gallery: { ...spaceInvite.gallery, inviterName: 42 } }],
    ['a memory row missing its id', memory({ memoryId: undefined })],
    ['a cleanup row missing its count', { gallery: { v: 1, kind: 'cleanup', queues: {} } }],
  ])('falls back to the row title and description for %s', (_, data) => {
    expect(view(row(data))).toEqual({
      title: 'English title from the server',
      description: 'English description from the server',
    });
  });

  test('leaves rows without data.gallery as they are', () => {
    const albumRow = row({ albumId: 'album-1' }, { type: NotificationType.AlbumInvite });
    expect(view(albumRow)).toEqual({
      title: 'English title from the server',
      description: 'English description from the server',
    });
    expect(view(row(undefined, { description: undefined }))).toEqual({
      title: 'English title from the server',
      description: undefined,
    });
  });
});

describe('galleryNotificationRoute', () => {
  test.each([
    ['spaceNewAssets', spaceNewAssets(), '/spaces/space-1'],
    ['spaceInvite', spaceInvite, '/spaces/space-2'],
    ['memory', memory(), '/memories/memory-1'],
    ['cleanup', cleanup, '/utilities/cleanup'],
  ])('sends a %s row to its page', (_, data, expected) => {
    expect(galleryNotificationRoute(row(data))).toBe(expected);
  });

  test.each([
    ['an unknown version', { gallery: { ...spaceInvite.gallery, v: 2 } }],
    ['an unknown kind', { gallery: { v: 1, kind: 'personSuggestion' } }],
    ['a space row without a space id', spaceNewAssets({ spaceId: 7 })],
    ['a row without data.gallery', { albumId: 'album-1' }],
    ['a row without data', undefined],
  ])('has no target for %s', (_, data) => {
    expect(galleryNotificationRoute(row(data))).toBeUndefined();
  });
});
