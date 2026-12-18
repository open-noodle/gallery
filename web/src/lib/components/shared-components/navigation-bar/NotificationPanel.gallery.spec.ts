// Gallery: the bell renders and deep-links Gallery's `Custom` rows (`data.gallery`) through
// `#lib/gallery/notifications.ts`; upstream rows keep upstream's behaviour.
import NotificationPanel from '#lib/components/shared-components/navigation-bar/NotificationPanel.svelte';
import { useNotifyMessages } from '#lib/gallery/notifications.test-helpers.ts';
import { test } from '#test/unit/fixtures.ts';
import type { PageComponent } from '#test/unit/mocks/mock.ts';
import { NotificationLevel, NotificationType, type NotificationDto } from '@immich/sdk';
import { page } from 'vitest/browser';

useNotifyMessages();

const row = (overrides: Partial<NotificationDto>): NotificationDto => ({
  id: 'notification-1',
  createdAt: new Date().toISOString(),
  level: NotificationLevel.Info,
  type: NotificationType.Custom,
  title: 'English title from the server',
  description: 'English description from the server',
  ...overrides,
});

const galleryRows = [
  {
    kind: 'spaceNewAssets',
    gallery: {
      v: 1,
      kind: 'spaceNewAssets',
      spaceId: 'space-1',
      spaceName: 'Family',
      actorIds: ['user-1', 'user-2'],
      actorNames: ['Anna', 'Ben'],
      actorCount: 2,
      count: 23,
    },
    text: 'Anna and 1 other added 23 photos to Family',
    url: '/spaces/space-1',
  },
  {
    kind: 'spaceInvite',
    gallery: {
      v: 1,
      kind: 'spaceInvite',
      spaceId: 'space-2',
      spaceName: 'Holidays',
      inviterId: 'u',
      inviterName: 'Ben',
    },
    text: 'Ben invited you to Holidays',
    url: '/spaces/space-2',
  },
  {
    kind: 'memory',
    gallery: {
      v: 1,
      kind: 'memory',
      memoryId: 'memory-1',
      memoryType: 'on_this_day',
      showAt: '2026-12-14T00:00:00.000Z',
      hideAt: '2026-12-15T00:00:00.000Z',
      yearsAgo: 1,
      assetCount: 5,
    },
    text: '1 year ago today: 5 photos',
    url: '/memories/memory-1',
  },
  {
    kind: 'cleanup',
    gallery: { v: 1, kind: 'cleanup', newCount: 12, queues: { blurry: 12 } },
    text: '12 new photos to tidy up',
    url: '/utilities/cleanup',
  },
];

const markedRead = (id: string) => ({ params: { id }, body: { readAt: expect.any(String) } });

describe('NotificationPanel with Gallery rows', () => {
  test.for(galleryRows)(
    'renders a $kind row localized, marks it read and opens its page on click',
    async ({ gallery, text, url }, { api, render, router, settle }) => {
      const notification = row({ data: { gallery } });
      api.on({
        getNotifications: () => ({ json: [notification] }),
        updateNotification: () => ({ json: { ...notification, readAt: new Date().toISOString() } }),
      });

      await render(NotificationPanel as PageComponent, async () => {});
      const item = page.getByText(text, { exact: true });
      await expect.element(item).toBeVisible();
      await expect.element(page.getByText('English description from the server')).not.toBeInTheDocument();

      await item.click();
      await settle();

      expect(api.updateNotification).toHaveBeenCalledWith(markedRead(notification.id));
      expect(router.url.pathname).toBe(url);
    },
  );

  test('a malformed Gallery row shows its title and only marks read on click', async ({
    api,
    render,
    router,
    settle,
  }) => {
    const notification = row({ data: { gallery: { v: 1, kind: 'spaceInvite', spaceId: 'space-2' } } });
    api.on({
      getNotifications: () => ({ json: [notification] }),
      updateNotification: () => ({ json: { ...notification, readAt: new Date().toISOString() } }),
    });

    await render(NotificationPanel as PageComponent, async () => {});
    const item = page.getByText('English title from the server', { exact: true });
    await expect.element(item).toBeVisible();
    await expect.element(page.getByText('English description from the server')).toBeVisible();

    await item.click();
    await settle();

    expect(api.updateNotification).toHaveBeenCalledWith(markedRead(notification.id));
    expect(router.history).toEqual([]);
  });

  test('an upstream row renders and behaves as before', async ({ api, render, router, settle }) => {
    const notification = row({
      type: NotificationType.SystemMessage,
      title: 'Server maintenance',
      description: 'Tonight',
    });
    api.on({
      getNotifications: () => ({ json: [notification] }),
      updateNotification: () => ({ json: { ...notification, readAt: new Date().toISOString() } }),
    });

    await render(NotificationPanel as PageComponent, async () => {});
    const item = page.getByText('Server maintenance', { exact: true });
    await expect.element(item).toBeVisible();
    await expect.element(page.getByText('Tonight')).toBeVisible();

    await item.click();
    await settle();

    expect(api.updateNotification).toHaveBeenCalledWith(markedRead(notification.id));
    expect(router.history).toEqual([]);
  });
});
