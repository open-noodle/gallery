import { Route } from '#lib/route.ts';
import { load } from './+page.ts';

describe('/link', () => {
  it('sends target=backups to Maintenance, which holds the database backups', () => {
    const event = { url: new URL('https://gallery.example.com/link?target=backups') };
    expect(() => (load as (event: unknown) => void)(event)).toThrow(
      expect.objectContaining({ status: 307, location: Route.systemMaintenance() }),
    );
  });
});
