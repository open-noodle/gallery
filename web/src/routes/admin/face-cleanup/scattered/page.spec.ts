import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { Route } from '#lib/route.ts';
import type { ScatteredPersonDto } from '@immich/sdk';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import Page from './+page.svelte';

// The list of people who are probably a mix of faces (specs/2026-12-22-scattered-people-design.md).

vi.mock('#lib/components/layouts/AdminPageLayout.svelte', async () => {
  const { default: stub } = await import('#lib/gallery/__mocks__/admin-page-layout.stub.svelte');
  return { default: stub };
});

const user = (id: string) => ({ id, name: `User ${id}` });

const person = (over: Partial<ScatteredPersonDto> = {}): ScatteredPersonDto => ({
  id: 'person-1',
  ownerId: 'u1',
  name: 'Alice',
  thumbnailFaceId: 'face-1',
  faceCount: 1244,
  averageDistance: 0.6,
  medianFaceSize: 56,
  ...over,
});

const respond = (people: ScatteredPersonDto[]) =>
  sdkMock.getScatteredPeople.mockResolvedValue({ people, minFaces: 50, minAverageDistance: 0.5 });

const renderPage = (users = [user('u1')]) =>
  render(Page, { data: { users, meta: { title: '' } } } as unknown as Parameters<typeof render<typeof Page>>[1]);

describe('scattered people page', () => {
  beforeEach(() => {
    vi.resetAllMocks();
  });

  it('lists the people in the order of the server, each linking to their manual review', async () => {
    respond([person({ id: 'worst', name: 'Zoe' }), person({ id: 'second', name: 'Alice', averageDistance: 0.51 })]);
    await renderPage();

    await expect.element(page.getByTestId('scattered-list')).toBeInTheDocument();
    const links = page.getByTestId('scattered-list').getByRole('link').elements();
    expect(links.map((link) => link.getAttribute('href'))).toEqual([
      Route.viewFaceCleanupManualPerson({ id: 'worst' }),
      Route.viewFaceCleanupManualPerson({ id: 'second' }),
    ]);
  });

  it('shows an unnamed person as such, and no picture when there is none', async () => {
    respond([person({ name: '  ', thumbnailFaceId: null })]);
    await renderPage();

    const row = page.getByTestId('scattered-person-person-1');
    await expect.element(row).toMatchTextContent('admin.face_cleanup_unnamed');
    expect(row.element().querySelector('img')).toBeNull();
  });

  it('names the owner only when there is more than one user', async () => {
    respond([person({ ownerId: 'u2' })]);
    const { unmount } = await renderPage([user('u1'), user('u2')]);
    await expect.element(page.getByTestId('scattered-person-person-1')).toMatchTextContent('User u2');
    await unmount();

    respond([person()]);
    await renderPage();
    await expect.element(page.getByTestId('scattered-person-person-1')).not.toMatchTextContent('User u1');
  });

  it('says so when nobody is scattered', async () => {
    respond([]);
    await renderPage();

    await expect.element(page.getByTestId('scattered-empty')).toBeInTheDocument();
  });

  it('shows an error instead of the empty message, and retries', async () => {
    sdkMock.getScatteredPeople.mockRejectedValueOnce(new Error('unavailable'));
    await renderPage();

    await expect.element(page.getByTestId('scattered-error')).toBeInTheDocument();
    await expect.element(page.getByTestId('scattered-empty')).not.toBeInTheDocument();

    respond([person()]);
    await page.getByTestId('scattered-retry').click();
    await expect.element(page.getByTestId('scattered-list')).toBeInTheDocument();
    await expect.element(page.getByTestId('scattered-error')).not.toBeInTheDocument();
  });
});
