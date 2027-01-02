import StorageMigrationPage from '#lib/gallery/storage-migration/StorageMigrationPage.svelte';
import { GiB, stored, useEnglish } from '#lib/gallery/storage-migration/storage-migration.test-helpers.ts';
import { addFiles, countFiles, noFiles, type StoredFiles } from '#lib/gallery/storage-migration/storage-migration.ts';
import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { getServerFeaturesQuery } from '#lib/queries/server-info.query.ts';
import { test as base } from '#test/unit/fixtures.ts';
import { StorageMigrationDirection } from '@immich/sdk';
import { modalManager, toastManager } from '@immich/ui';
import { expect } from 'vitest';
import { cleanup } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';

const batchId = '3f8a6c1e-9b2d-4e7a-8c15-0d2f6b7a91e4';
const olderBatchId = '9d1c2b3a-1111-4222-8333-444455556666';
const idle = { isActive: false, active: 0, completed: 0, failed: 0, delayed: 0, waiting: 0 };
const running = { ...idle, isActive: true, active: 5, waiting: 3000 };

const library = stored({ originals: 1000, thumbnails: 3000 }, 50 * GiB);
const external = stored({ originals: 400, sidecars: 5 }, 10 * GiB);

/** Where the files of the server are. A test changes it the way a migration would. */
type Server = {
  savesToS3: boolean;
  onDisk: StoredFiles;
  external: StoredFiles;
  inS3: StoredFiles;
  status: typeof idle;
  /** What the server waits for before it says how many files there were when it was asked. */
  counting?: Promise<void>;
  cannotCount?: boolean;
};

type Fixtures = {
  /** Opens the page of a server that saves to S3 and still has its library on disk, unless the test says otherwise. */
  open: (server?: Partial<Server>) => Promise<Server>;
  /** The page asks for the status every five seconds. */
  nextPoll: () => Promise<void>;
  /** Opens the page and moves everything to S3 from there. */
  migrate: () => Promise<Server>;
};

const test = base.extend<Fixtures>({
  open: async ({ api, data, render, settle }, use) => {
    await use(async (overrides = {}) => {
      const server: Server = { savesToS3: true, onDisk: library, external, inS3: noFiles, status: idle, ...overrides };
      data.serverFeatures.s3Storage = server.savesToS3;
      queryClient.removeQueries(getServerFeaturesQuery());
      await featureFlagsManager.init();
      api.on({
        getEstimate: async ({ params: { direction, includeExternalLibraries } }) => {
          const { cannotCount, counting } = server;
          const onDisk = includeExternalLibraries ? addFiles(server.onDisk, server.external) : server.onDisk;
          const files = direction === StorageMigrationDirection.ToS3 ? onDisk : server.inS3;
          await counting;
          if (cannotCount) {
            return { status: 504, json: { message: 'Gateway Timeout' } };
          }
          return { json: { ...files, direction, fileCounts: { ...files.fileCounts, total: countFiles(files) } } };
        },
        getStatus: () => ({ json: server.status }),
      });
      await render(StorageMigrationPage, () => Promise.resolve());
      await settle();
      return server;
    });
  },
  nextPoll: async ({ settle }, use) => {
    await use(async () => {
      vi.advanceTimersByTime(5000);
      await settle();
    });
  },
  migrate: async ({ api, nextPoll, open, settle }, use) => {
    await use(async () => {
      const server = await open();
      api.on({
        start: () => {
          Object.assign(server, { onDisk: noFiles, inS3: library });
          return { status: 201, json: { batchId } };
        },
      });
      await startButton().click();
      await settle();
      await nextPoll();
      expect(api.start).toHaveBeenCalled();
      await expect.element(page.getByText(/none of Gallery's own files is left on disk/)).toBeVisible();
      return server;
    });
  },
});

const title = () => page.getByRole('heading', { level: 1 });
const startButton = () => page.getByRole('button', { name: /^start migration$/i });
const map = () => page.getByRole('region', { name: 'Where your files are' });

const rollBackButton = () => page.getByRole('button', { name: 'Roll back', exact: true });

const batchIdField = () => page.getByRole('textbox', { name: 'Batch ID' });

const typeBatchId = async (id = batchId) => {
  await page.getByRole('button', { name: /^Roll back a migration/ }).click();
  await userEvent.fill(batchIdField(), id);
};

const rollBack = async (id?: string) => {
  await typeBatchId(id);
  await rollBackButton().click();
};

/** What the app does when its websocket is connected again. */
const reconnect = () => queryClient.invalidateQueries();

beforeAll(() => {
  vi.useFakeTimers({ toFake: ['setInterval', 'clearInterval'] });
  return () => vi.useRealTimers();
});
useEnglish();

describe('before a migration', () => {
  test('shows where the files are', async ({ open }) => {
    await open({ inS3: stored({ originals: 7 }, GiB) });

    await expect.element(title()).toHaveTextContent('Move your files to S3');
    await expect.element(map()).toMatchTextContent('On disk 4,000 files 50 GiB of originals');
    await expect.element(map()).toMatchTextContent('7 files 1 GiB of originals');
    await expect.element(page.getByText(/^405 more files \(10 GiB of originals\)/)).toBeVisible();
    await expect.element(page.getByText(/IMMICH_STORAGE_BACKEND=disk/)).toBeVisible();
    await expect.element(page.getByText(/^Back up the database before a large migration/)).toBeVisible();
  });

  test('says so when everything is in S3', async ({ open }) => {
    await open({ onDisk: noFiles, external: noFiles, inS3: library });

    await expect.element(title()).toHaveTextContent('All your files are in S3');
    await expect.element(startButton()).not.toBeInTheDocument();
  });

  test('offers external libraries when only they are left', async ({ api, open, settle }) => {
    api.on({ start: () => ({ status: 201, json: { batchId } }) });
    await open({ onDisk: noFiles, inS3: library });
    await expect.element(title()).toHaveTextContent("Gallery's own files are all in S3");
    await expect.element(startButton()).not.toBeInTheDocument();

    await page.getByRole('switch').click();
    await expect.element(map()).toMatchTextContent('0 files Not counting your external libraries');
    await startButton().click();
    await settle();

    expect(api.start).toHaveBeenCalledWith({ body: expect.objectContaining({ includeExternalLibraries: true }) });
  });

  test('moves files back to disk when the server saves there', async ({ api, open, settle }) => {
    api.on({ start: () => ({ status: 201, json: { batchId } }) });
    await open({ savesToS3: false, onDisk: stored({ originals: 7 }, GiB), inS3: library });

    await expect.element(title()).toHaveTextContent('Move your files back to disk');
    await expect.element(map()).toMatchTextContent('7 files 1 GiB of originals, not counting your external libraries');
    await expect.element(page.getByRole('switch')).not.toBeInTheDocument();
    await startButton().click();
    await settle();

    expect(api.start).toHaveBeenCalledWith({ body: expect.objectContaining({ direction: 'toDisk' }) });
  });

  test('explains how to switch to S3 when the server does not use it', async ({ open }) => {
    await open({ savesToS3: false });

    await expect.element(title()).toHaveTextContent("Your files are on this server's disk");
    await expect.element(page.getByText('To move files to S3, switch the server to S3 first')).toBeVisible();
    await expect.element(startButton()).not.toBeInTheDocument();
  });

  test('follows the server when it comes back with the other storage', async ({ data, open, settle }) => {
    await open({ savesToS3: false, inS3: stored({ originals: 7 }, GiB) });
    await page.getByRole('radio', { name: 'Delete it from S3' }).click();

    data.serverFeatures.s3Storage = true;
    await reconnect();
    await settle();

    await expect.element(title()).toHaveTextContent('Move your files to S3');
    await expect.element(page.getByRole('radio', { name: 'Keep the copy on disk' })).toBeChecked();
  });

  test('says why the files could not be counted, and does not take that for none', async ({ open, settle }) => {
    const server = await open({ cannotCount: true });
    await expect.element(title()).toHaveTextContent('Gallery could not count your files');
    await expect.element(page.getByRole('alert')).toMatchTextContent('Gateway Timeout');
    await typeBatchId();

    const counting = Promise.withResolvers<void>();
    Object.assign(server, { cannotCount: false, counting: counting.promise });
    await page.getByRole('button', { name: 'Retry' }).click();
    await expect.element(page.getByRole('alert')).not.toBeInTheDocument();
    await expect.element(title()).not.toBeInTheDocument();

    counting.resolve();
    await settle();
    await expect.element(title()).toHaveTextContent('Move your files to S3');
    await expect.element(batchIdField()).toHaveValue(batchId);
  });

  test('keeps the error and what was typed while it asks again', async ({ api, render, settle }) => {
    let answer = Promise.resolve();
    api.on({
      getStatus: async () => {
        await answer;
        return { status: 502, json: { message: 'Bad Gateway' } };
      },
    });
    await render(StorageMigrationPage, () => Promise.resolve());
    await settle();
    await typeBatchId();

    const next = Promise.withResolvers<void>();
    answer = next.promise;
    vi.advanceTimersByTime(5000);
    await expect.poll(() => api.getStatus.calls).toHaveLength(2);
    await expect.element(page.getByRole('alert')).toMatchTextContent('Bad Gateway');

    next.resolve();
    await settle();
    await expect.element(batchIdField()).toHaveValue(batchId);

    await page.getByRole('button', { name: 'Retry' }).click();
    await expect.poll(() => api.getStatus.calls).toHaveLength(3);
  });

  test('keeps what was typed when the app asks for everything again', async ({ open, settle }) => {
    await open();
    await typeBatchId();

    await reconnect();
    await settle();

    await expect.element(batchIdField()).toHaveValue(batchId);
  });
});

describe('a migration', () => {
  test('is followed from its start to its end', async ({ api, nextPoll, open, settle }) => {
    const server = await open();
    api.on({
      start: () => {
        server.status = running;
        return { status: 201, json: { batchId } };
      },
    });

    await startButton().click();
    await settle();

    expect(api.start).toHaveBeenCalledWith({
      body: {
        direction: 'toS3',
        deleteSource: false,
        concurrency: 5,
        includeExternalLibraries: false,
        fileTypes: {
          originals: true,
          thumbnails: true,
          previews: true,
          fullsize: true,
          encodedVideos: true,
          sidecars: true,
          personThumbnails: true,
          profileImages: true,
        },
      },
    });
    await expect.element(title()).toHaveTextContent('Moving your files to S3');
    await expect.element(title()).toHaveFocus();
    await expect.element(page.getByText('3,005')).toBeVisible();
    await expect.element(page.getByText(batchId)).toBeVisible();

    Object.assign(server, { status: idle, onDisk: noFiles, inS3: library });
    await nextPoll();

    await expect.element(title()).toHaveTextContent("Gallery's own files are all in S3");
    await expect.element(map()).toMatchTextContent('4,000 files 50 GiB of originals');
    await expect
      .element(page.getByText("No file is waiting, and none of Gallery's own files is left on disk."))
      .toBeVisible();
    await expect.element(page.getByText(batchId)).toBeVisible();
  });

  test('leaves the focus where the admin went while it was being started', async ({ api, open, settle }) => {
    const server = await open();
    const answer = Promise.withResolvers<void>();
    api.on({
      start: async () => {
        await answer.promise;
        server.status = running;
        return { status: 201, json: { batchId } };
      },
    });
    const elsewhere = document.createElement('input');
    document.body.append(elsewhere);
    await startButton().click();
    elsewhere.focus();
    answer.resolve();
    await settle();

    expect(api.start).toHaveBeenCalled();
    await expect.element(title()).toHaveTextContent('Moving your files to S3');
    expect(document.activeElement).toBe(elsewhere);
    elsewhere.remove();
  });

  test('asks before it deletes, and has no batch ID to save then', async ({ api, nextPoll, open, settle }) => {
    const server = await open();
    api.on({
      start: () => {
        server.status = running;
        return { status: 201, json: { batchId } };
      },
    });
    await page.getByRole('radio', { name: 'Delete it from disk' }).click();

    await startButton().click();
    await page.getByRole('button', { name: 'Cancel' }).click();
    await settle();
    expect(api.start).not.toHaveBeenCalled();

    await startButton().click();
    await page.getByRole('button', { name: 'Move and delete from disk' }).click();
    await settle();
    expect(api.start).toHaveBeenCalledWith({ body: expect.objectContaining({ deleteSource: true }) });
    await expect.element(title()).toHaveTextContent('Moving your files to S3');
    await expect.element(page.getByText(batchId)).not.toBeInTheDocument();

    Object.assign(server, { status: idle, onDisk: noFiles, inS3: library });
    await nextPoll();
    await expect.element(page.getByText('Finished')).toBeVisible();
    await expect.element(page.getByText(batchId)).not.toBeInTheDocument();
  });

  test('says that it deletes from the folders of external libraries', async ({ api, open }) => {
    await open();
    await page.getByRole('switch').click();
    await page.getByRole('radio', { name: 'Delete it from disk' }).click();

    await startButton().click();
    const dialog = page.getByRole('dialog');
    await expect.element(dialog).toMatchTextContent('Included, 405 files');
    await expect.element(dialog).toMatchTextContent('including from your external library folders');

    await page.getByRole('button', { name: 'Cancel' }).click();
    expect(api.start).not.toHaveBeenCalled();
  });

  test('can no longer be confirmed when the page shows something else', async ({
    api,
    data,
    nextPoll,
    open,
    settle,
  }) => {
    const server = await open({ inS3: library });
    const dialog = page.getByRole('dialog');
    const ask = async () => {
      await page.getByRole('radio', { name: /^Delete it from/ }).click();
      await startButton().click();
      await expect.element(dialog).toBeVisible();
    };

    await ask();
    data.serverFeatures.s3Storage = false;
    await reconnect();
    await settle();
    await expect.element(title()).toHaveTextContent('Move your files back to disk');
    await expect.element(dialog).not.toBeInTheDocument();

    await ask();
    server.status = running;
    await nextPoll();
    await expect.element(title()).toHaveTextContent('Moving your files back to disk');
    await expect.element(dialog).not.toBeInTheDocument();

    server.status = idle;
    await nextPoll();
    await ask();
    cleanup();
    await expect.element(dialog).not.toBeInTheDocument();
    expect(api.start).not.toHaveBeenCalled();
  });

  test('moves files in the direction that was confirmed', async ({ api, data, open, settle }) => {
    // a dialog that is closing already when the server switches
    const answer = Promise.withResolvers<boolean>();
    const dialog = vi.spyOn(modalManager, 'open').mockReturnValue({ onClose: answer.promise, close: vi.fn() } as never);
    api.on({ start: () => ({ status: 400, json: { message: 'Cannot migrate to S3' } }) });
    await open({ inS3: library });
    await page.getByRole('radio', { name: 'Delete it from disk' }).click();
    await startButton().click();
    expect(dialog).toHaveBeenCalledOnce();
    dialog.mockRestore();

    data.serverFeatures.s3Storage = false;
    await reconnect();
    await settle();
    answer.resolve(true);
    await settle();

    expect(api.start).toHaveBeenCalledWith({
      body: expect.objectContaining({ direction: 'toS3', deleteSource: true }),
    });
    await expect.element(title()).toHaveTextContent('Move your files back to disk');
    await expect.element(page.getByRole('alert')).not.toBeInTheDocument();
  });

  test('keeps its batch ID on the page until the admin leaves', async ({ api, data, nextPoll, open, settle }) => {
    const server = await open();
    api.on({
      start: () => {
        server.status = running;
        return { status: 201, json: { batchId } };
      },
    });
    await startButton().click();
    await settle();
    expect(api.start).toHaveBeenCalled();

    Object.assign(server, { status: idle, onDisk: noFiles, inS3: library, cannotCount: true });
    await nextPoll();
    await expect.element(title()).toHaveTextContent('Gallery could not count your files');
    await expect.element(page.getByText(/^No file is waiting. If a file could not be moved/)).toBeVisible();
    await expect.element(page.getByText(batchId)).toBeVisible();

    server.cannotCount = false;
    await page.getByRole('button', { name: 'Retry' }).click();
    await settle();
    await expect.element(title()).toHaveTextContent("Gallery's own files are all in S3");
    await expect.element(page.getByText(batchId)).toBeVisible();

    // the counts the page has are better than none
    server.cannotCount = true;
    await reconnect();
    await settle();
    await expect.element(title()).toHaveTextContent("Gallery's own files are all in S3");

    server.cannotCount = false;
    data.serverFeatures.s3Storage = false;
    await reconnect();
    await settle();
    await expect.element(title()).toHaveTextContent('Move your files back to disk');
    await expect.element(page.getByText(/none of Gallery's own files is left on disk/)).toBeVisible();
    await expect.element(page.getByText(batchId)).toBeVisible();
  });

  test('that already runs is shown at once, without counting files', async ({ api, nextPoll, open }) => {
    const server = await open({ status: running });
    await expect.element(title()).toHaveTextContent('Moving your files to S3');
    expect(api.getEstimate).not.toHaveBeenCalled();
    await expect.element(page.getByText('Batch ID')).not.toBeInTheDocument();

    Object.assign(server, { status: idle, onDisk: stored({ thumbnails: 49 }), inS3: library });
    await nextPoll();

    await expect.element(title()).toHaveTextContent("49 of Gallery's own files are still on disk");
    await expect.element(page.getByText(/^No file is waiting. If a file could not be moved/)).toBeVisible();
    await expect.element(page.getByText('Finished')).toHaveClass(/amber/);
  });

  test('does not end with an error from before it', async ({ nextPoll, open, settle }) => {
    const server = await open();
    // the page keeps its counts, and the query its error
    server.cannotCount = true;
    await reconnect();
    await settle();
    server.status = running;
    await nextPoll();
    await expect.element(title()).toHaveTextContent('Moving your files to S3');

    const counting = Promise.withResolvers<void>();
    Object.assign(server, { status: idle, cannotCount: false, counting: counting.promise });
    vi.advanceTimersByTime(5000);
    await expect.element(title()).not.toBeInTheDocument();
    await expect.element(page.getByRole('alert')).not.toBeInTheDocument();

    counting.resolve();
    await settle();
    await expect.element(page.getByText('Finished')).toBeVisible();
  });

  test('says how many jobs stopped with an error', async ({ api, nextPoll, open, settle }) => {
    const server = await open({ status: { ...idle, failed: 4 } });
    api.on({
      start: () => {
        Object.assign(server, { onDisk: noFiles, inS3: library, status: { ...idle, failed: 7 } });
        return { status: 201, json: { batchId } };
      },
    });

    await startButton().click();
    await settle();
    await nextPoll();

    expect(api.start).toHaveBeenCalled();
    await expect.element(page.getByText(/3 jobs stopped with an error while the migration ran/)).toBeVisible();
    await expect.element(page.getByText('Finished')).toHaveClass(/amber/);
  });

  test('can leave files behind', async ({ api, nextPoll, open, settle }) => {
    const server = await open();
    api.on({
      start: () => {
        Object.assign(server, { onDisk: stored({ thumbnails: 49 }), inS3: library, status: { ...idle, failed: 3 } });
        return { status: 201, json: { batchId } };
      },
    });

    await startButton().click();
    await settle();
    await nextPoll();

    expect(api.start).toHaveBeenCalled();
    await expect.element(title()).toHaveTextContent("49 of Gallery's own files are still on disk");
    await expect
      .element(page.getByText('No file is waiting. 49 files were not moved, and the server log says why.'))
      .toBeVisible();
    await expect.element(page.getByText('Finished')).toHaveClass(/amber/);
  });

  test('does not call files of other types left behind', async ({ api, nextPoll, open, settle }) => {
    const server = await open();
    api.on({
      start: () => {
        Object.assign(server, { onDisk: stored({ thumbnails: 3000 }), inS3: stored({ originals: 1000 }) });
        return { status: 201, json: { batchId } };
      },
    });
    await page.getByRole('button', { name: 'Choose file types' }).click();
    await page.getByRole('checkbox', { name: 'Thumbnails', exact: true }).click();

    await startButton().click();
    await settle();
    await nextPoll();

    expect(api.start).toHaveBeenCalled();
    await expect.element(page.getByText('No file is waiting, and every file you chose was moved.')).toBeVisible();
    await expect.element(page.getByText('Finished')).toHaveClass(/green/);
  });

  test('keeps its last numbers while the server does not answer', async ({ api, nextPoll, open }) => {
    await open({ status: running });
    api.on({ getStatus: () => ({ status: 502, json: { message: 'Bad Gateway' } }) });

    await nextPoll();

    await expect.element(page.getByText('The server does not answer right now')).toBeVisible();
    await expect.element(page.getByText('3,005')).toBeVisible();
  });
});

describe('a migration that does not start', () => {
  test('says that S3 cannot be reached', async ({ api, data, open, settle }) => {
    const message = 'S3 connection test failed: connect ECONNREFUSED 192.168.1.20:9000';
    api.on({ start: () => ({ status: 400, json: { message } }) });
    await open();

    await startButton().click();
    await settle();

    expect(api.start).toHaveBeenCalled();
    await expect
      .element(page.getByRole('alert'))
      .toMatchTextContent('The connection to S3 failed, so nothing was started');
    await expect.element(page.getByRole('alert')).toMatchTextContent(message);
    await expect.element(startButton()).toBeEnabled();

    // one way out of it, and then the page is about the other direction
    data.serverFeatures.s3Storage = false;
    await reconnect();
    await settle();
    await expect.element(page.getByRole('alert')).not.toBeInTheDocument();
  });

  test('counts the files again', async ({ api, open, settle }) => {
    const server = await open();
    api.on({
      start: () => {
        // they were moved from another tab
        Object.assign(server, { onDisk: noFiles, inS3: library });
        return { status: 400, json: { message: 'No files to migrate' } };
      },
    });

    await startButton().click();
    await settle();

    expect(api.start).toHaveBeenCalled();
    await expect.element(page.getByRole('alert')).toMatchTextContent('No files to migrate');
    await expect.element(title()).toHaveTextContent("Gallery's own files are all in S3");
  });

  test('says why, until the migration that was in the way has ended', async ({ api, nextPoll, open, settle }) => {
    const message = 'A storage migration is already in progress';
    api.on({ start: () => ({ status: 400, json: { message } }) });
    const server = await open();

    await startButton().click();
    await settle();
    expect(api.start).toHaveBeenCalled();
    await expect.element(page.getByRole('alert')).toMatchTextContent(`The migration was not started ${message}`);

    server.status = running;
    await nextPoll();
    await expect.element(title()).toHaveTextContent('Moving your files to S3');

    server.status = idle;
    await nextPoll();
    await expect.element(page.getByText('Finished')).toBeVisible();
    await expect.element(page.getByRole('alert')).not.toBeInTheDocument();
  });

  test('is not called refused while the server may have started it', async ({ api, nextPoll, open, settle }) => {
    api.on({ start: () => ({ status: 504, json: { message: 'Gateway Timeout' } }) });
    const server = await open();

    await startButton().click();
    await settle();
    expect(api.start).toHaveBeenCalled();
    await expect.element(page.getByRole('alert')).toMatchTextContent('The server did not confirm the start');

    server.status = running;
    await nextPoll();
    await expect.element(title()).toHaveTextContent('Moving your files to S3');
  });
});

describe('a rollback', () => {
  const nothing = { status: 201, json: { rolledBack: 0, failed: 0, total: 0 } };

  /** What is on disk now was rolled back, and not left there by the migration that ended. */
  const isNotAboutFilesLeft = async () => {
    await expect.element(title()).toHaveTextContent('Move your files to S3');
    await expect.element(page.getByText(/^No file is waiting. If a file could not be moved/)).toBeVisible();
  };

  test('counts the files again and says how many were rolled back', async ({ api, open, settle }) => {
    const server = await open({ onDisk: noFiles, inS3: library });
    api.on({
      rollback: () => {
        Object.assign(server, { onDisk: library, inS3: noFiles });
        return { status: 201, json: { rolledBack: 4000, failed: 0, total: 4000 } };
      },
    });

    await rollBack();
    await settle();

    expect(api.rollback).toHaveBeenCalledWith({ params: { batchId } });
    await expect.element(page.getByText('4,000 files were rolled back')).toBeVisible();
    await expect.element(title()).toHaveTextContent('Move your files to S3');
    await expect.element(map()).toMatchTextContent('On disk 4,000 files');
  });

  for (const { name, cannotCount, count } of [
    { name: 'the first count', cannotCount: true, count: () => page.getByRole('button', { name: 'Retry' }).click() },
    { name: 'a later count', cannotCount: false, count: () => void reconnect() },
  ]) {
    test(`drops ${name} when it is still running`, async ({ api, open, settle }) => {
      const server = await open({ onDisk: noFiles, inS3: library, cannotCount });
      const counting = Promise.withResolvers<void>();
      Object.assign(server, { cannotCount: false, counting: counting.promise });
      await count();
      api.on({
        rollback: () => {
          Object.assign(server, { onDisk: library, inS3: noFiles, counting: undefined });
          return { status: 201, json: { rolledBack: 4000, failed: 0, total: 4000 } };
        },
      });

      await rollBack();
      await expect.element(title()).toHaveTextContent('Move your files to S3');

      counting.resolve();
      await settle();
      expect(api.rollback).toHaveBeenCalled();
      await expect.element(title()).toHaveTextContent('Move your files to S3');
      await expect.element(map()).toMatchTextContent('On disk 4,000 files');
    });
  }

  test('says so when the files cannot be counted afterwards', async ({ api, open, settle }) => {
    const server = await open({ onDisk: noFiles, inS3: library });
    api.on({
      rollback: () => {
        server.cannotCount = true;
        return { status: 201, json: { rolledBack: 4000, failed: 0, total: 4000 } };
      },
    });

    await rollBack();
    await settle();

    expect(api.rollback).toHaveBeenCalled();
    await expect.element(title()).toHaveTextContent('Gallery could not count your files');
    await expect.element(page.getByText('4,000 files were rolled back')).toBeVisible();
  });

  test('and a start wait for each other', async ({ api, open, settle }) => {
    await open();
    const rolledBack = Promise.withResolvers<void>();
    const refused = Promise.withResolvers<void>();
    api.on({
      rollback: async () => {
        await rolledBack.promise;
        return { status: 201, json: { rolledBack: 0, failed: 0, total: 0 } };
      },
      start: async () => {
        await refused.promise;
        return { status: 400, json: { message: 'A storage migration is already in progress' } };
      },
    });

    await rollBack();
    await expect.element(startButton()).toBeDisabled();
    rolledBack.resolve();
    await settle();
    await expect.element(page.getByText('Nothing was rolled back')).toBeVisible();

    await startButton().click();
    await expect.element(startButton()).toBeDisabled();
    await expect.element(rollBackButton()).toBeDisabled();
    await expect.element(page.getByText('Nothing was rolled back')).not.toBeInTheDocument();
    refused.resolve();
    await settle();
    await expect.element(page.getByText('The migration was not started')).toBeVisible();

    await rollBackButton().click();
    await settle();
    await expect.element(page.getByText('The migration was not started')).not.toBeInTheDocument();
    expect(api.rollback).toHaveBeenCalled();
    expect(api.start).toHaveBeenCalled();
  });

  test('of the migration that just ended takes its result off the page', async ({ api, nextPoll, open, settle }) => {
    const server = await open();
    api.on({
      start: () => {
        Object.assign(server, { onDisk: noFiles, inS3: library });
        return { status: 201, json: { batchId } };
      },
      rollback: () => {
        Object.assign(server, { onDisk: library, inS3: noFiles });
        return { status: 201, json: { rolledBack: 4000, failed: 0, total: 4000 } };
      },
    });
    await startButton().click();
    await settle();
    await nextPoll();
    expect(api.start).toHaveBeenCalled();
    await expect.element(page.getByText('Finished')).toBeVisible();

    await rollBack();
    await settle();

    expect(api.rollback).toHaveBeenCalled();
    await expect.element(page.getByText('4,000 files were rolled back')).toBeVisible();
    await expect.element(page.getByText('Finished')).not.toBeInTheDocument();
    await expect.element(batchIdField()).not.toBeInTheDocument();
  });

  test('of an older migration leaves the batch ID of the one that just ended', async ({
    api,
    nextPoll,
    open,
    settle,
  }) => {
    const originals = stored({ originals: 1000 }, 50 * GiB);
    const thumbnails = stored({ thumbnails: 3000 });
    const server = await open({ onDisk: originals, inS3: thumbnails });
    api.on({
      start: () => {
        Object.assign(server, { onDisk: noFiles, inS3: library });
        return { status: 201, json: { batchId } };
      },
      rollback: () => {
        Object.assign(server, { onDisk: thumbnails, inS3: originals });
        return { status: 201, json: { rolledBack: 3000, failed: 0, total: 3000 } };
      },
    });
    await startButton().click();
    await settle();
    await nextPoll();
    expect(api.start).toHaveBeenCalled();
    await expect.element(page.getByText(batchId)).toBeVisible();

    await rollBack(olderBatchId);
    await settle();

    expect(api.rollback).toHaveBeenCalledWith({ params: { batchId: olderBatchId } });
    await expect.element(page.getByText('3,000 files were rolled back')).toBeVisible();
    await expect.element(page.getByText(batchId)).toBeVisible();
    await expect.element(batchIdField()).not.toBeInTheDocument();
    await isNotAboutFilesLeft();

    // also when nothing on the page tells of the rollback any more
    api.on({ start: () => ({ status: 400, json: { message: 'A storage migration is already in progress' } }) });
    await startButton().click();
    await settle();
    expect(api.start).toHaveBeenCalled();
    await expect.element(page.getByText('The migration was not started')).toBeVisible();
    await expect.element(page.getByText('3,000 files were rolled back')).not.toBeInTheDocument();
    await isNotAboutFilesLeft();
  });

  test('that could not do all files keeps the batch ID for another try', async ({ api, nextPoll, open, settle }) => {
    const server = await open();
    api.on({
      start: () => {
        Object.assign(server, { onDisk: noFiles, inS3: library });
        return { status: 201, json: { batchId } };
      },
      rollback: () => {
        Object.assign(server, { onDisk: stored({ thumbnails: 3000 }), inS3: stored({ originals: 1000 }, 50 * GiB) });
        return { status: 201, json: { rolledBack: 3000, failed: 1000, total: 4000 } };
      },
    });
    await startButton().click();
    await settle();
    await nextPoll();
    expect(api.start).toHaveBeenCalled();

    await rollBack();
    await settle();

    expect(api.rollback).toHaveBeenCalled();
    await expect.element(page.getByText('3,000 files were rolled back, 1,000 were not')).toBeVisible();
    await expect.element(title()).toHaveTextContent('Move your files to S3');
    await expect.element(map()).not.toMatchTextContent('not counting your external libraries');
    await expect.element(page.getByText(batchId)).toBeVisible();
    await expect.element(batchIdField()).toHaveValue(batchId);
  });

  test('whose answer got lost is counted all the same, also when the next try finds it done', async ({
    api,
    migrate,
    settle,
  }) => {
    const server = await migrate();
    api.on({
      // a proxy gives up while the server is still at it
      rollback: () => {
        Object.assign(server, { onDisk: stored({ thumbnails: 3000 }), inS3: stored({ originals: 1000 }, 50 * GiB) });
        return { status: 504, json: { message: 'Gateway Timeout' } };
      },
    });

    await rollBack();
    await settle();

    expect(api.rollback).toHaveBeenCalled();
    await expect.element(page.getByText('The server did not confirm the rollback')).toBeVisible();
    await expect.element(map()).toMatchTextContent('On disk 3,000 files');
    await isNotAboutFilesLeft();
    await expect.element(page.getByText(batchId)).toBeVisible();

    Object.assign(server, { onDisk: library, inS3: noFiles });
    api.on({ rollback: () => nothing });
    await rollBackButton().click();
    await settle();

    expect(api.rollback).toHaveBeenCalled();
    await expect.element(page.getByText('Nothing was rolled back')).toBeVisible();
    await expect.element(map()).toMatchTextContent('On disk 4,000 files');
    await isNotAboutFilesLeft();
    await expect.element(page.getByText(batchId)).toBeVisible();
    await expect.element(batchIdField()).toHaveValue(batchId);
  });

  test('that was done elsewhere does not make the files look left behind', async ({ api, migrate, settle }) => {
    const server = await migrate();
    Object.assign(server, { onDisk: library, inS3: noFiles });
    api.on({ rollback: () => nothing });

    await rollBack();
    await settle();

    expect(api.rollback).toHaveBeenCalled();
    await expect.element(page.getByText('Nothing was rolled back')).toBeVisible();
    await expect.element(map()).toMatchTextContent('On disk 4,000 files');
    await isNotAboutFilesLeft();
  });

  for (const { name, answer, says } of [
    { name: 'no migration has the batch ID', answer: nothing, says: 'Nothing was rolled back' },
    {
      name: 'the server refuses',
      answer: { status: 400, json: { message: 'No' } },
      says: 'Gallery could not roll this migration back',
    },
  ]) {
    test(`leaves the result of the last migration on the page when ${name}`, async ({ api, migrate, settle }) => {
      await migrate();
      api.on({ rollback: () => answer });

      await rollBack(olderBatchId);
      await settle();

      expect(api.rollback).toHaveBeenCalled();
      await expect.element(page.getByText(says)).toBeVisible();
      await expect.element(page.getByText(/none of Gallery's own files is left on disk/)).toBeVisible();
      await expect.element(page.getByText(batchId)).toBeVisible();
    });
  }

  test('says how many were not', async ({ api, open, settle }) => {
    api.on({ rollback: () => ({ status: 201, json: { rolledBack: 3997, failed: 3, total: 4000 } }) });
    await open();

    await rollBack();
    await settle();

    expect(api.rollback).toHaveBeenCalled();
    await expect.element(page.getByText('3,997 files were rolled back, 3 were not')).toBeVisible();
    await expect.element(batchIdField()).toHaveValue(batchId);
  });

  test('says when no migration has the batch ID, and keeps what was chosen', async ({ api, open, settle }) => {
    api.on({ rollback: () => nothing });
    await open();
    const choice = page.getByRole('radio', { name: 'Delete it from disk' });
    await choice.click();

    await rollBack();
    await settle();

    expect(api.rollback).toHaveBeenCalled();
    await expect.element(page.getByText('Nothing was rolled back')).toBeVisible();
    await expect.element(batchIdField()).toHaveValue(batchId);
    await expect.element(choice).toBeChecked();
  });

  test('is not called failed while the server may still be working on it', async ({ api, open, settle }) => {
    api.on({ rollback: () => ({ status: 504, json: { message: 'Gateway Timeout' } }) });
    await open();

    await rollBack();
    await settle();

    expect(api.rollback).toHaveBeenCalled();
    await expect.element(page.getByRole('alert')).toMatchTextContent('The server did not confirm the rollback');
  });
});

describe('an answer', () => {
  const refuse = () => ({ status: 400, json: { message: 'No' } });
  const isInView = (text: string) => {
    const { top, bottom } = page.getByText(text).element().getBoundingClientRect();
    return top >= 0 && bottom <= window.innerHeight;
  };

  beforeEach(() => page.viewport(800, 500));
  afterEach(() => page.viewport(1280, 720));

  test('comes into view, also above and below what is on the screen', async ({ api, open, settle }) => {
    api.on({ start: refuse, rollback: refuse });
    const server = await open();

    await startButton().click();
    await settle();
    expect(api.start).toHaveBeenCalled();
    await expect.poll(() => isInView('The migration was not started')).toBe(true);

    await rollBack();
    await settle();
    expect(api.rollback).toHaveBeenCalled();
    await expect.poll(() => isInView('Gallery could not roll this migration back')).toBe(true);

    api.on({ rollback: () => ({ status: 201, json: { rolledBack: 4000, failed: 0, total: 4000 } }) });
    Object.assign(server, { onDisk: library, inS3: noFiles });
    await rollBackButton().click();
    await settle();
    expect(api.rollback).toHaveBeenCalled();
    await expect.poll(() => isInView('4,000 files were rolled back')).toBe(true);
  });

  test('is still in view after the page has grown with the new counts', async ({ api, migrate, settle }) => {
    // some browsers can keep what is on the screen in its place then, but not all, and not always
    document.body.style.overflowAnchor = 'none';
    onTestFinished(() => void document.body.style.removeProperty('overflow-anchor'));
    const server = await migrate();
    api.on({
      rollback: () => {
        const counting = new Promise<void>((resolve) => setTimeout(resolve, 200));
        Object.assign(server, { onDisk: library, inS3: noFiles, counting });
        return { status: 504, json: { message: 'Gateway Timeout' } };
      },
    });

    await rollBack();
    await expect.element(map()).toMatchTextContent('On disk 4,000 files');
    await settle();

    expect(api.rollback).toHaveBeenCalled();
    await expect.poll(() => isInView('The server did not confirm the rollback')).toBe(true);
  });
});

describe('a page that was left', () => {
  const message = 'S3 connection test failed: connect ETIMEDOUT';

  test('does not take the migration it saw then for one that just ended', async ({ open }) => {
    await open({ status: running });
    await expect.element(title()).toHaveTextContent('Moving your files to S3');
    cleanup();

    await open({ onDisk: noFiles, inS3: library });

    await expect.element(title()).toHaveTextContent("Gallery's own files are all in S3");
    await expect.element(page.getByText('Finished')).not.toBeInTheDocument();
  });

  for (const [name, act] of Object.entries({ start: () => startButton().click(), rollback: rollBack })) {
    test(`tells in a toast why a ${name} failed`, async ({ api, logger, open, settle }) => {
      const toast = vi.spyOn(toastManager, 'danger').mockReturnValue({} as never);
      const answer = Promise.withResolvers<void>();
      const refuse = async () => {
        await answer.promise;
        return { status: 400, json: { message } };
      };
      api.on({ start: refuse, rollback: refuse });
      await open();
      await act();

      cleanup();
      answer.resolve();
      await settle();

      expect(api[name as 'start' | 'rollback']).toHaveBeenCalled();
      expect(toast).toHaveBeenCalledExactlyOnceWith(expect.stringContaining(message));
      expect(logger.error).toHaveBeenCalledWith(/handleError.*400/);
      toast.mockRestore();
    });
  }
});
