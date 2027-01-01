import {
  AssetMediaStatus,
  getAssetInfo,
  getSpacePersonRule,
  listSpacePersonProfiles,
  setUserOnboarding,
  SharedSpaceRole,
  SpacePersonMode,
  SpacePersonState,
  updatePerson,
} from '@immich/sdk';
import { devices, expect, test } from '@playwright/test';
import { randomUUID } from 'node:crypto';
import { readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { thumbnailUtils } from 'src/gallery-timeline.js';
import { asBearerAuth, baseUrl, utils } from 'src/utils.js';

const fixtures = process.env.GALLERY_FACE_FIXTURES;
const adminToken = process.env.GALLERY_E2E_ADMIN_TOKEN;

test.use({
  ...devices['iPhone 13'],
  browserName: 'webkit',
  locale: 'en-US',
  launchOptions: { executablePath: process.env.GALLERY_WEBKIT_EXECUTABLE },
});

test('real face recognition shares new photos by default and existing matches only on request', async ({
  browser,
  context,
  page,
  request,
}) => {
  if (!fixtures || !adminToken) {
    return test.skip(true, 'Requires a disposable Gallery instance with ML and local face fixtures');
  }
  test.setTimeout(240_000);
  expect(new URL(baseUrl).hostname).toBe('127.0.0.1');
  utils.initSdk();
  const member = (name: string) =>
    utils.userSetup(adminToken, {
      name,
      email: `${randomUUID()}@e2e.test`,
      password: randomUUID(),
      shouldChangePassword: false,
    });
  const owner = await member('Uploader');
  const viewer = await member('Viewer');
  const auth = { headers: asBearerAuth(owner.accessToken) };
  const read = { headers: asBearerAuth(viewer.accessToken) };
  await setUserOnboarding({ onboardingDto: { isOnboarded: true } }, auth);
  await setUserOnboarding({ onboardingDto: { isOnboarded: true } }, read);
  const { id: spaceId } = await utils.createSpace(owner.accessToken, { name: 'Family ML' });
  await utils.addSpaceMember(owner.accessToken, spaceId, { userId: viewer.userId, role: SharedSpaceRole.Viewer });
  const rule = () => getSpacePersonRule({ spaceId }, auth);
  const viewerStatus = async (id: string) => {
    const response = await request.get(`/api/assets/${id}`, read);
    return response.status();
  };
  const upload = async (name: string) => {
    const filename = `${name}.jpg`;
    const asset = await utils.createAsset(
      owner.accessToken,
      {
        fileCreatedAt: '2015-03-10T00:00:00.000Z',
        assetData: { filename, bytes: await readFile(join(fixtures, filename)) },
      },
      { allowDuplicate: true },
    );
    expect(asset.status).toBe(AssetMediaStatus.Created);
    return asset.id;
  };
  const wait = { timeout: 60_000 };
  const button = (name: string) => page.getByRole('dialog').getByRole('button', { name, exact: true });
  const open = async () => {
    const loaded = page.waitForResponse((response) => response.url().includes('/timeline/buckets'));
    await page.goto(`/spaces/${spaceId}`);
    await loaded;
    await page.getByRole('button', { name: 'Auto-add by person', exact: true }).tap({ timeout: 25_000 });
    await expect(page.getByRole('dialog')).toBeVisible();
  };
  await utils.setAuthCookies(context, owner.accessToken);
  expect(await rule()).toMatchObject({ state: SpacePersonState.Off, supportsIncludeExisting: true });
  await open();
  await expect(page.getByText('No matching people found')).toBeVisible();
  await page.goto('/photos');
  const seeds = await Promise.all(['obama', 'obama_small', 'obama-1080p'].map((name) => upload(name)));
  const profiles = async () => {
    const result = await listSpacePersonProfiles({ spaceId }, auth);
    return result.items;
  };
  await expect.poll(profiles, wait).toHaveLength(1);
  const [{ personGroupId }] = await profiles();
  for (const id of seeds) {
    await expect.poll(() => getAssetInfo({ id }, auth), wait).toMatchObject({ people: [{ id: personGroupId }] });
  }
  await updatePerson({ id: personGroupId, personUpdateDto: { name: 'Test profile' } }, auth);
  await open();
  await page.getByText('Test profile', { exact: true }).click();
  const onlyNew = page.getByRole('radio', { name: 'New photos only' });
  const allPhotos = page.getByRole('radio', { name: 'Existing and new photos' });
  await expect(onlyNew).toBeChecked();
  await expect(allPhotos).not.toBeChecked();
  await button('Enable').click();
  await expect
    .poll(rule)
    .toMatchObject({ state: SpacePersonState.Active, mode: SpacePersonMode.Automatic, pendingCount: 0 });
  await expect(button('Edit')).toBeVisible();
  await expect(button('Add to space')).toHaveCount(0);
  const firstNew = await upload('obama-720p');
  await expect.poll(() => viewerStatus(firstNew), wait).toBe(200);
  for (const id of seeds) {
    expect(await viewerStatus(id)).toBe(400);
  }
  const { revision } = await rule();
  await button('Edit').click();
  await expect(onlyNew).toBeChecked();
  await allPhotos.check();
  await button('Save').click();
  await expect
    .poll(async () => {
      const current = await rule();
      return current.revision;
    }, wait)
    .not.toBe(revision);
  await expect.poll(rule, wait).toMatchObject({ mode: SpacePersonMode.Automatic, existingRemaining: 0 });
  for (const id of seeds) {
    await expect.poll(() => viewerStatus(id), wait).toBe(200);
  }
  const auto = await upload('obama2');
  await expect.poll(() => viewerStatus(auto), wait).toBe(200);
  expect(await getAssetInfo({ id: auto }, auth)).toMatchObject({ ownerId: owner.userId });
  await button('Pause').click();
  await expect.poll(rule).toMatchObject({ state: SpacePersonState.Paused });
  const paused = await upload('obama-480p');
  await expect.poll(() => getAssetInfo({ id: paused }, auth), wait).toMatchObject({ people: [{ id: personGroupId }] });
  expect(await viewerStatus(paused)).toBe(400);
  expect(await viewerStatus(auto)).toBe(200);
  const second = await browser.newContext({ ...devices['iPhone 13'], baseURL: baseUrl, locale: 'en-US' });
  try {
    await utils.setAuthCookies(second, viewer.accessToken);
    const shared = await second.newPage();
    await shared.goto(`/spaces/${spaceId}`);
    for (const id of [...seeds, firstNew, auto]) {
      await expect(thumbnailUtils.withAssetId(shared, id)).toBeVisible();
    }
    await expect(thumbnailUtils.locator(shared)).toHaveCount(seeds.length + 2);
    await expect(shared.getByRole('button', { name: 'Auto-add by person', exact: true })).toHaveCount(0);
  } finally {
    await second.close();
  }
});
