import { AddressInfo } from 'node:net';
import { immichVersion, serverVersion } from 'src/constants.js';
import { createBlockedServer, renderBlockLog, renderBlockPage } from 'src/gallery/utils/blocked-server.js';
import { DatabaseBlock } from 'src/gallery/utils/database-compatibility.js';

const fromImmich: DatabaseBlock = {
  reason: 'newer-immich',
  migration: '1899999999999-FromANewerImmich',
  hasGalleryData: false,
  lastImmichVersion: '9.8.7',
};

describe('blocked server', () => {
  it.each([renderBlockLog, renderBlockPage])(
    'tells a new user to go back to Immich, without a backup (%o)',
    (render) => {
      const text = render(fromImmich);
      expect(text).toContain('last used by Immich 9.8.7');
      expect(text).toContain(`This Gallery release (${serverVersion}) is built on Immich ${immichVersion}`);
      expect(text).toContain('You do not need to restore a backup');
      expect(text).toContain('/guides/switch-to-gallery');
      expect(text).toContain('1899999999999-FromANewerImmich');
    },
  );

  it('says a newer Immich version when it does not know which', () => {
    const text = renderBlockLog({ ...fromImmich, lastImmichVersion: undefined });
    expect(text).toContain('last used by a newer Immich version');
    expect(text).not.toContain('undefined');
  });

  it('warns an existing Gallery user what the older backup costs', () => {
    const text = renderBlockLog({ ...fromImmich, hasGalleryData: true });
    expect(text).toContain('Start Immich 9.8.7 again');
    expect(text).toContain('You lose everything added since then');
    expect(text).not.toContain('You do not need to restore a backup');
  });

  it('points a database from a newer Gallery at the rollback guide', () => {
    const text = renderBlockLog({ reason: 'newer-gallery', migration: '1-A', hasGalleryData: true });
    expect(text).toContain('newer Gallery release');
    expect(text).toContain('rolling-back-to-an-earlier-release');
  });

  it('escapes what comes from the database', () => {
    expect(renderBlockPage({ ...fromImmich, migration: '1-<script>' })).not.toContain('<script>');
  });

  it('answers 503 everywhere: JSON to apps, the page to browsers', async () => {
    const server = createBlockedServer(fromImmich);
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    const url = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
    try {
      for (const path of ['/api/server/ping', '/api?x=1', '/.well-known/immich']) {
        const response = await fetch(url + path);
        expect(response.status).toBe(503);
        await expect(response.json()).resolves.toMatchObject({ statusCode: 503 });
      }
      for (const path of ['/', '/photos', '/apiary']) {
        const response = await fetch(url + path);
        expect(response.status).toBe(503);
        await expect(response.text()).resolves.toContain('Your photos and your database are fine');
      }
    } finally {
      server.close();
    }
  });
});
