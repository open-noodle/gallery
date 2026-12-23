import { LoginResponseDto, updateAsset } from '@immich/sdk';
import { expect, test, type Page } from '@playwright/test';
import { execSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { PNG } from 'pngjs';
import { asBearerAuth, utils } from 'src/utils.js';

/**
Creates a Google Takeout zip file with the expected directory structure:
  Takeout/Google Photos/<albumName>/<filename>
  Takeout/Google Photos/<albumName>/<filename>.json  (sidecar)
*/
function createTakeoutZip(
  items: {
    filename: string;
    album: string;
    favorite?: boolean;
    lat?: number;
    lng?: number;
    timestamp?: string;
    description?: string;
  }[],
): string {
  const tmpDir = mkdtempSync(join(tmpdir(), 'takeout-'));
  const baseDir = join(tmpDir, 'Takeout', 'Google Photos');

  for (const item of items) {
    const albumDir = join(baseDir, item.album);
    mkdirSync(albumDir, { recursive: true });

    // Create a unique 1x1 PNG for each item
    const png = new PNG({ width: 1, height: 1 });
    const hash = item.filename.length + item.album.length;
    png.data[0] = hash % 256;
    png.data[1] = (hash * 7) % 256;
    png.data[2] = (hash * 13) % 256;
    png.data[3] = 255;
    writeFileSync(join(albumDir, item.filename), PNG.sync.write(png));

    // Create sidecar JSON
    const sidecar = {
      title: item.filename,
      description: item.description ?? '',
      photoTakenTime: { timestamp: item.timestamp ?? '1609459200' },
      geoData: { latitude: item.lat ?? 0, longitude: item.lng ?? 0 },
      favorited: item.favorite ?? false,
      archived: false,
    };
    writeFileSync(join(albumDir, `${item.filename}.json`), JSON.stringify(sidecar));
  }

  const zipPath = join(tmpDir, 'takeout.zip');
  execSync(`cd "${tmpDir}" && zip -r takeout.zip Takeout`, { stdio: 'ignore' });
  return zipPath;
}

async function importUntilFailure(page: Page, zipPath: string) {
  await page.goto('/import');
  await page.locator('input[type="file"][accept^=".zip"]').setInputFiles(zipPath);
  await page.getByTestId('next-button').click();
  await page.getByTestId('import-button').click();
  await expect(page.getByRole('button', { name: 'Retry Failed' })).toBeVisible({ timeout: 30_000 });
}

test.describe('Google Photos Import', () => {
  let admin: LoginResponseDto;
  let zipPath: string;
  const zipPaths: string[] = [];

  test.beforeAll(async () => {
    utils.initSdk();
    await utils.resetDatabase();
    admin = await utils.adminSetup();

    zipPath = createTakeoutZip([
      { filename: 'IMG_001.png', album: 'Vacation', favorite: true, lat: 48.85, lng: 2.35, timestamp: '1609459200' },
      { filename: 'IMG_002.png', album: 'Vacation', lat: 48.86, lng: 2.36, timestamp: '1609545600' },
      { filename: 'IMG_003.png', album: 'Family', timestamp: '1609632000' },
    ]);
    zipPaths.push(zipPath);
  });

  test.afterAll(() => {
    for (const path of zipPaths) {
      rmSync(join(path, '..'), { recursive: true, force: true });
    }
  });

  test('should complete the full Google Photos import flow', async ({ context, page }) => {
    await utils.setAuthCookies(context, admin.accessToken);

    // Increase timeout for multi-step flow
    test.setTimeout(60_000);

    // Add the zip. It is read as soon as it is picked.
    await page.goto('/import');
    await page.locator('input[type="file"][accept^=".zip"]').setInputFiles(zipPath);
    await expect(page.getByText('takeout.zip')).toBeVisible();
    await page.locator('[data-testid="next-button"]').click();

    // Review: albums visible means the scan found our photos
    await expect(page.locator('[data-testid="albums-section"]')).toBeVisible({ timeout: 30_000 });
    await expect(page.locator('[data-testid="album-Vacation"]')).toBeVisible();
    await expect(page.locator('[data-testid="album-Family"]')).toBeVisible();

    // Click import
    await page.locator('[data-testid="import-button"]').click();

    await expect(page.getByText(/import complete/i)).toBeVisible({ timeout: 30_000 });
  });

  test('should add the details when the answer to an upload was lost', async ({ context, page }) => {
    await utils.setAuthCookies(context, admin.accessToken);
    const path = createTakeoutZip([{ filename: 'lost.png', album: 'Lost', description: 'From Google' }]);
    zipPaths.push(path);

    // The server stores the photo; the page only sees a network error.
    await page.addInitScript(() => {
      let isLost = false;
      // eslint-disable-next-line unicorn/no-global-object-property-assignment
      globalThis.XMLHttpRequest = class extends XMLHttpRequest {
        constructor() {
          super();
          // Added first, so that it runs before the listener that reads the answer.
          this.addEventListener('load', (event) => {
            if (isLost || !this.responseURL.endsWith('/api/assets')) {
              return;
            }
            isLost = true;
            event.stopImmediatePropagation();
            this.dispatchEvent(new ProgressEvent('error'));
          });
        }
      };
    });
    await importUntilFailure(page, path);
    const findDescriptions = async () => {
      const { assets } = await utils.searchAssets(admin.accessToken, { originalFileName: 'lost.png', withExif: true });
      return assets.items.map(({ exifInfo }) => exifInfo?.description);
    };
    expect(await findDescriptions()).toEqual(['']);

    await page.getByRole('button', { name: 'Retry Failed' }).click();
    await expect(page.getByText(/import complete/i)).toBeVisible({ timeout: 30_000 });
    await expect.poll(findDescriptions).toEqual(['From Google']);
  });

  test('should keep the edits of a photo that arrived another way after its upload failed', async ({
    context,
    page,
  }) => {
    await utils.setAuthCookies(context, admin.accessToken);
    const path = createTakeoutZip([{ filename: 'phone.png', album: 'Phone', description: 'From Google' }]);
    zipPaths.push(path);

    // The upload never reaches the server.
    await page.route('**/api/assets', (route) => route.abort());
    await importUntilFailure(page, path);
    await page.unroute('**/api/assets');

    const bytes = readFileSync(join(path, '../Takeout/Google Photos/Phone/phone.png'));
    const { id } = await utils.createAsset(admin.accessToken, { assetData: { bytes, filename: 'phone.png' } });
    await updateAsset(
      { id, updateAssetDto: { description: 'My own words' } },
      { headers: asBearerAuth(admin.accessToken) },
    );

    await page.getByRole('button', { name: 'Retry Failed' }).click();
    await expect(page.getByText(/import complete/i)).toBeVisible({ timeout: 30_000 });
    const asset = await utils.getAssetInfo(admin.accessToken, id);
    expect(asset.exifInfo?.description).toBe('My own words');
  });
});
