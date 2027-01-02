import QueryTestWrapper from '#lib/gallery/components/query-test-wrapper.svelte';
import TakeoutImport from '#lib/gallery/import/TakeoutImport.svelte';
import TakeoutImportPanel from '#lib/gallery/import/TakeoutImportPanel.svelte';
import { saveUnfinishedImport } from '#lib/gallery/import/unfinished-import.ts';
import { takeoutImportManager as manager } from '#lib/gallery/managers/takeout-import-manager.svelte.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { uploadTakeoutItem } from '#lib/utils/google-takeout-uploader.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import type { Component } from 'svelte';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

vi.mock('#lib/utils/google-takeout-uploader.ts', { spy: true });

const upload = vi.mocked(uploadTakeoutItem);

const show = (component: Component) => render(QueryTestWrapper, { component, componentProps: {} });

const media = (path: string, date?: string) => {
  const name = path.split('/').at(-1)!;
  const files = [{ path: `Takeout/Google Photos/${path}`, file: new File([path], name) }];
  if (date) {
    const sidecar = { title: name, photoTakenTime: { timestamp: String(Date.parse(date) / 1000) } };
    files.push({
      path: `Takeout/Google Photos/${path}.json`,
      file: new File([JSON.stringify(sidecar)], `${name}.json`),
    });
  }
  return files;
};
const library = [
  ...media('Trip/1.jpg', '2021-01-01'),
  ...media('Family/2.jpg', '2020-01-01'),
  ...media('Photos from 2021/3.jpg'),
];
const addLibrary = async () => {
  manager.addSources({
    sources: [{ kind: 'folder', name: 'Takeout', load: () => Promise.resolve(library) }],
    unsupported: [],
  });
  await vi.waitFor(() => expect(manager.canReview).toBe(true));
};

test.beforeEach(({ data }) => {
  authManager.setUser(data.user);
  authManager.setPreferences(factory.preferences());
  manager.reset();
  localStorage.clear();
  upload.mockReset();
  upload.mockImplementation((item) => Promise.resolve({ assetId: `asset-${item.name}`, status: 'imported' }));
});

test('takes files dropped on the page before the app-wide upload does', async () => {
  const appWide = vi.fn();
  document.body.addEventListener('drop', appWide);
  await show(TakeoutImport);

  const transfer = new DataTransfer();
  transfer.items.add(new File(['x'], 'takeout-001.rar'));
  const drop = new DragEvent('drop', { dataTransfer: transfer, bubbles: true, cancelable: true });
  document.body.dispatchEvent(drop);
  document.body.removeEventListener('drop', appWide);

  expect(drop.defaultPrevented).toBe(true);
  expect(appWide).not.toHaveBeenCalled();
  await expect.element(page.getByText('import_unsupported')).toBeVisible();
});

test('says where an earlier import stopped', async () => {
  saveUnfinishedImport({ done: 40, total: 100 });
  await show(TakeoutImport);
  await expect.element(page.getByText('import_unfinished_title')).toBeVisible();
  await page.getByRole('button', { name: 'close' }).click();
  await expect.element(page.getByText('import_unfinished_title')).not.toBeInTheDocument();
  expect(manager.unfinished).toBeUndefined();
});

test('reviews albums, year folders and undated photos', async () => {
  await show(TakeoutImport);
  await addLibrary();
  await page.getByTestId('next-button').click();

  await expect.element(page.getByTestId('album-Trip').getByRole('checkbox')).toBeChecked();
  await expect.element(page.getByTestId('undated-items')).toBeVisible();
  await expect.element(page.getByTestId('album-Photos from 2021')).not.toBeVisible();

  await page.getByRole('textbox', { name: 'search_albums' }).fill('fam');
  await expect.element(page.getByTestId('album-Trip')).not.toBeInTheDocument();
  // Only the albums on screen are changed.
  await page.getByRole('button', { name: 'import_deselect_all' }).click();
  expect([...manager.selectedAlbums]).toEqual(['Trip']);

  await page.getByRole('button', { name: 'back' }).click();
  await expect.element(page.getByTestId('drop-zone')).toBeVisible();
  await expect.element(page.getByTestId('takeout-sources')).toBeVisible();
});

test('warns before photos go into an album other people can see', async ({ data }) => {
  const albumUsers = factory.albumUsers({ owner: data.user });
  data.addAlbums([
    factory.album({ id: 'trip', albumName: 'Trip', albumUsers }),
    factory.album({ id: 'family', albumName: 'Family', albumUsers, shared: true }),
  ]);
  await show(TakeoutImport);
  await addLibrary();
  await page.getByTestId('next-button').click();
  await expect.element(page.getByTestId('album-Trip')).toMatchTextContent(/import_album_existing$/);
  await expect.element(page.getByTestId('album-Family')).toMatchTextContent(/import_album_existing_shared$/);
});

test('does not import until the shared albums are known', async ({ api, data, logger }) => {
  const albumUsers = factory.albumUsers({ owner: data.user });
  const family = factory.album({ id: 'family', albumName: 'Family', albumUsers, shared: true });
  api.on({ getAllAlbums: () => ({ status: 500, json: { message: 'down' } }) });
  await show(TakeoutImport);
  await addLibrary();
  await page.getByTestId('next-button').click();
  await expect.element(page.getByText('import_albums_unavailable')).toBeVisible();
  await expect.element(page.getByTestId('import-button')).toBeDisabled();
  expect(logger.error).toHaveBeenCalledWith(/Failed to load albums/);

  api.on({ getAllAlbums: () => ({ json: [family] }) });
  await page.getByRole('button', { name: 'retry' }).click();
  await expect.element(page.getByTestId('album-Family')).toMatchTextContent(/import_album_existing_shared$/);
  await expect.element(page.getByText('import_albums_unavailable')).not.toBeInTheDocument();
  await expect.element(page.getByTestId('import-button')).toBeEnabled();
});

test('shows how many photos are in the trash', async ({ api }) => {
  upload.mockResolvedValueOnce({ assetId: 'asset-1', status: 'duplicate', isTrashed: true });
  await show(TakeoutImport);
  await addLibrary();
  await page.getByTestId('next-button').click();
  await page.getByTestId('import-button').click();
  await expect.element(page.getByTestId('status-trashed')).toMatchTextContent(/1/);
  await expect.element(page.getByTestId('status-duplicates')).toMatchTextContent(/0/);
  await vi.waitFor(() => expect(manager.phase).toBe('done'));
  expect(api.createAlbum).toHaveBeenCalled();
});

test('lists what failed and offers a retry', async ({ api }) => {
  upload.mockResolvedValueOnce({ assetId: '', status: 'error', error: new Error('File is damaged') });
  await show(TakeoutImport);
  await addLibrary();
  await page.getByTestId('next-button').click();
  await page.getByTestId('import-button').click();

  await expect.element(page.getByTestId('status-failed')).toMatchTextContent(/1/);
  await expect.element(page.getByTestId('import_items_failed')).toMatchTextContent(/File is damaged/);
  await page.getByRole('button', { name: 'import_retry_failed' }).click();
  await expect.element(page.getByTestId('status-imported')).toMatchTextContent(/3/);
  await expect.element(page.getByTestId('import_items_failed')).not.toBeInTheDocument();
  await vi.waitFor(() => expect(manager.phase).toBe('done'));
  // The retry fills only the album of the photo that failed. The other one has all its photos from the first run.
  expect(api.createAlbum).toHaveBeenCalledWith({ body: { albumName: 'Family', assetIds: ['asset-2.jpg'] } });
  expect(api.createAlbum).toHaveBeenCalledWith({ body: { albumName: 'Trip', assetIds: ['asset-1.jpg'] } });
  expect(api.addAssetsToAlbum).not.toHaveBeenCalled();
});

test('follows a running import on other pages and guards the tab', async ({ api }) => {
  let finish = () => {};
  upload.mockImplementation(
    (item) => new Promise((resolve) => (finish = () => resolve({ assetId: item.name, status: 'imported' }))),
  );
  const leave = () => {
    const event = new Event('beforeunload', { cancelable: true });
    dispatchEvent(event);
    return event.defaultPrevented;
  };
  await show(TakeoutImportPanel);
  await addLibrary();
  await expect.element(page.getByTestId('takeout-import-panel')).not.toBeInTheDocument();
  expect(leave()).toBe(false);

  await manager.review();
  manager.start();
  await expect.element(page.getByTestId('takeout-import-panel')).toBeVisible();
  expect(leave()).toBe(true);

  for (let done = 1; done <= 3; done++) {
    finish();
    await vi.waitFor(() => expect(manager.imported).toBe(done));
  }
  await vi.waitFor(() => expect(manager.phase).toBe('done'));
  expect(leave()).toBe(false);
  await page.getByRole('button', { name: 'close' }).click();
  await expect.element(page.getByTestId('takeout-import-panel')).not.toBeInTheDocument();
  expect(api.createAlbum).toHaveBeenCalled();
});
