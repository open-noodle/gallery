import { getHelmetHeaders } from '#test/medium/mocks/helmet.ts';
import type { Page, Route } from '@playwright/test';
import { createServer } from 'node:http';
import type { AddressInfo } from 'node:net';

const PHOTO = `<svg xmlns="http://www.w3.org/2000/svg" width="1440" height="1080"><defs><linearGradient id="a"><stop stop-color="#c33"/><stop offset="1" stop-color="#36c"/></linearGradient></defs><rect width="1440" height="1080" fill="url(#a)"/></svg>`;

/**
Serves every photo as `IMMICH_S3_SERVE_MODE=redirect` does: the server answers with a redirect to another origin, which
allows CORS. A real server, because Playwright does not route what a redirect leads to. Its origin is added to the page's
security policy, as the server does with the bucket's (server/src/gallery/utils/helmet-s3.ts).
*/
export const servePhotosFromStorage = async (page: Page) => {
  const requests: { hasOrigin: boolean }[] = [];
  const host = createServer((request, response) => {
    requests.push({ hasOrigin: !!request.headers.origin });
    response.writeHead(200, { 'Content-Type': 'image/svg+xml', 'Access-Control-Allow-Origin': '*' }).end(PHOTO);
  });
  await new Promise<void>((resolve) => host.listen(0, '127.0.0.1', resolve));
  const { port } = host.address() as AddressInfo;
  const origin = `http://127.0.0.1:${port}`;
  const pages = '**/create**';
  const allowHost = async (route: Route) => {
    // The development server sends no policy, and has no build to take one from.
    if (route.request().resourceType() !== 'document' || process.env.PLAYWRIGHT_DEV_SERVER) {
      return route.fallback();
    }
    const response = await route.fetch();
    const headers = { ...response.headers(), ...getHelmetHeaders() };
    headers['content-security-policy'] = headers['content-security-policy'].replaceAll(
      /(img|media|connect)-src 'self'/g,
      (directive) => `${directive} ${origin}`,
    );
    return route.fulfill({ response, headers });
  };
  const photos = /\/api\/assets\/[^/]+\/(thumbnail|original)/;
  const redirect = (route: Route) => {
    const { pathname } = new URL(route.request().url());
    return route.fulfill({ status: 302, headers: { location: `${origin}${pathname}` } });
  };
  // Chromium takes a page that a test answers for a public one, which may not reach this computer unasked.
  await page.context().grantPermissions(['local-network-access']);
  await page.route(photos, redirect);
  await page.route(pages, allowHost);
  return {
    requests,
    // The page is reused by the next test, which must not be sent to a host that is gone.
    [Symbol.asyncDispose]: async () => {
      await page.unroute(photos, redirect);
      await page.unroute(pages, allowHost);
      await page.context().clearPermissions();
      host.close();
    },
  };
};
