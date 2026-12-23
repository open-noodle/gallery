import { Route } from '#lib/route.ts';
import { factory } from '#test/common/factories.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import type { Page } from '@playwright/test';
import { BlobWriter, TextReader, ZipWriter } from '@zip.js/zip.js';
import { execFile } from 'node:child_process';
import { mkdir, writeFile } from 'node:fs/promises';
import path from 'node:path';
import { promisify } from 'node:util';

// The parts of the import that need a real browser: native drags, the folder picker, reading an archive from disk,
// and an upload that outlives its page.
const albums = { Trip: ['1.jpg', '2.jpg'], Family: ['3.jpg', '4.jpg'] };
const entries = Object.entries(albums).flatMap(([album, names]) => [
  { name: `Takeout/Google Photos/${album}/metadata.json`, text: JSON.stringify({ title: album }) },
  ...names.flatMap((name) => [
    { name: `Takeout/Google Photos/${album}/${name}`, text: `${album}/${name}` },
    {
      name: `Takeout/Google Photos/${album}/${name}.json`,
      text: JSON.stringify({ title: name, photoTakenTime: { timestamp: '1609459200' } }),
    },
  ]),
]);

const createZip = async (directory: string) => {
  const writer = new ZipWriter(new BlobWriter());
  for (const { name, text } of entries) {
    await writer.add(name, new TextReader(text));
  }
  const file = path.join(directory, 'takeout-20261220T101500Z-001.zip');
  const zip = await writer.close();
  await writeFile(file, Buffer.from(await zip.arrayBuffer()));
  return file;
};

const createFolder = async (directory: string) => {
  for (const { name, text } of entries) {
    const file = path.join(directory, name);
    await mkdir(path.dirname(file), { recursive: true });
    await writeFile(file, text);
  }
  return path.join(directory, 'Takeout');
};

const createTgz = async (directory: string) => {
  await createFolder(directory);
  const file = path.join(directory, 'takeout-20261220T101500Z-1-001.tgz');
  await promisify(execFile)('tar', ['-czf', file, '-C', directory, 'Takeout']);
  return file;
};

/** Holds uploads back until released, and counts them. */
const mockUploads = async (page: Page) => {
  let release = () => {};
  const held = new Promise<void>((resolve) => (release = resolve));
  const uploads = { count: 0, release };
  await page.route(
    ({ pathname }) => pathname === '/api/assets',
    async (route) => {
      if (route.request().method() !== 'POST') {
        return route.fallback();
      }
      uploads.count++;
      if (uploads.count > 1) {
        await held;
      }
      const id = `00000000-0000-4000-8000-${String(uploads.count).padStart(12, '0')}`;
      return route.fulfill({ status: 201, json: { id, status: 'created' } });
    },
  );
  return uploads;
};

const drop = async (page: Page, file: string) => {
  const box = await page.getByTestId('drop-zone').boundingBox();
  const session = await page.context().newCDPSession(page);
  const event = {
    x: box!.x + box!.width / 2,
    y: box!.y + box!.height / 2,
    data: { items: [], files: [file], dragOperationsMask: 1 },
  };
  await session.send('Input.dispatchDragEvent', { type: 'dragEnter', ...event });
  await session.send('Input.dispatchDragEvent', { type: 'dragOver', ...event });
  await expect(page.getByTestId('drop-zone')).toHaveAttribute('data-dragging', 'true');
  await session.send('Input.dispatchDragEvent', { type: 'drop', ...event });
  await session.detach();
};

test.describe('Google Photos import', () => {
  test.beforeEach(async ({ page }) => {
    await page.goto(Route.import());
    await expect(page.getByTestId('drop-zone')).toBeVisible();
  });

  for (const [kind, create] of [
    ['zip', createZip],
    ['tgz', createTgz],
    ['folder', createFolder],
  ] as const) {
    test(`reads a dropped ${kind} instead of uploading it as it is`, async ({ page }, testInfo) => {
      const uploads = await mockUploads(page);
      await mkdir(testInfo.outputPath(), { recursive: true });
      await drop(page, await create(testInfo.outputPath()));

      await expect(page.getByTestId('takeout-sources').getByRole('listitem')).toHaveAttribute('data-status', 'ready');
      await page.getByTestId('next-button').click();
      await expect(page.getByTestId('album-Trip')).toBeVisible();
      await expect(page.getByTestId('album-Family')).toBeVisible();
      expect(uploads.count).toBe(0);
    });
  }

  test('reads a picked folder whose albums share file names', async ({ page }, testInfo) => {
    await page.locator('input[webkitdirectory]').setInputFiles(await createFolder(testInfo.outputPath()));
    await expect(page.getByTestId('takeout-sources').getByRole('listitem')).toHaveCount(1);
    await expect(page.getByTestId('next-button')).toBeEnabled();
  });

  test('keeps importing while another page is open', async ({ page, api }, testInfo) => {
    api.on({ updateAsset: ({ params }) => ({ json: factory.asset({ id: params.id }) }) });
    const uploads = await mockUploads(page);
    await mkdir(testInfo.outputPath(), { recursive: true });
    await page.locator('input[accept^=".zip"]').setInputFiles(await createZip(testInfo.outputPath()));
    await page.getByTestId('next-button').click();
    await page.getByTestId('import-button').click();
    await expect.poll(() => uploads.count).toBe(2);

    await page.locator(`a[href="${Route.albums()}"]`).first().click();
    const panel = page.getByTestId('takeout-import-panel');
    await expect(panel).toBeVisible();
    uploads.release();
    await expect.poll(() => uploads.count).toBe(4);

    await panel.getByRole('link').click();
    await expect(page.getByTestId('status-imported')).toContainText('4');
    await expect(page.getByTestId('status-albums')).toContainText('2');
    expect(api.createAlbum).toHaveBeenCalled();
    expect(api.updateAsset).toHaveBeenCalled();
  });
});
