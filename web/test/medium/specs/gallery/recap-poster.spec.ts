import { factory } from '#test/common/factories.ts';
import { fullRecap } from '#test/common/gallery/recap.ts';
import { expect, test } from '#test/medium/fixtures.ts';
import { MemoryType } from '@immich/sdk';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';

// The server lets the bucket's origin through its content security policy, which the preview server does not know, and
// Chrome keeps pages from servers on this machine.
test.use({ bypassCSP: true, launchOptions: { args: ['--disable-features=LocalNetworkAccessChecks'] } });

// S3 redirects to the bucket's own origin by default, and a canvas with a photo loaded without CORS cannot be saved.
test('saves the last page as a picture when the photos come from another origin', async ({ page, api, data }) => {
  const png = Buffer.from(
    'iVBORw0KGgoAAAANSUhEUgAAAAEAAAABCAYAAAAfFcSJAAAADUlEQVR42mNk+M9QDwADhgGAWjR9awAAAABJRU5ErkJggg==',
    'base64',
  );
  const bucket = createServer((request, response) => {
    const { origin } = request.headers;
    response.writeHead(200, { 'content-type': 'image/png', ...(origin && { 'access-control-allow-origin': '*' }) });
    response.end(png);
  });
  await new Promise<void>((resolve) => bucket.listen(0, '127.0.0.1', resolve));
  const { port } = bucket.address() as AddressInfo;
  await page.route('**/api/assets/*/thumbnail*', (route) =>
    route.fulfill({
      status: 302,
      headers: { location: `http://127.0.0.1:${port}/photo.png`, 'access-control-allow-origin': '*' },
    }),
  );
  api.on({ getRecap: () => ({ json: fullRecap({ pages: ['poster'] }) }) });
  const memory = factory.memory({
    type: MemoryType.Rule,
    seenAt: '2026-01-01T00:00:00.000Z',
    data: { ruleId: 'year_recap', context: { year: 2025 } },
    assets: [factory.asset()],
  });
  data.addMemories(memory);
  await page.goto(`/recaps/${memory.id}`);

  // the mock matches every download to an API operation, and this picture is made in the browser
  page.removeAllListeners('download');
  const download = page.waitForEvent('download');
  await page.getByRole('button', { name: 'recap_save_poster' }).click();
  const picture = await download;
  expect(picture.suggestedFilename()).toBe('recap-2025.jpg');
  bucket.close();
});
