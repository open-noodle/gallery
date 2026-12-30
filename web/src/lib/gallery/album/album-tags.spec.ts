import { Route } from '#lib/route.ts';
import { factory } from '#test/unit/factories.ts';
import { test as base } from '#test/unit/fixtures.ts';
import type { AlbumResponseDto, TagResponseDto } from '@immich/sdk';
import { cleanup } from 'vitest-browser-svelte';
import { page, userEvent, type Locator } from 'vitest/browser';
import AlbumsPage from '../../../routes/(user)/albums/+page.svelte';
import { load as loadAlbums } from '../../../routes/(user)/albums/+page.ts';
import AlbumPage from '../../../routes/(user)/albums/[albumId=id]/[[photos=photos]]/[[assetId=id]]/+page.svelte';
import { load as loadAlbum } from '../../../routes/(user)/albums/[albumId=id]/[[photos=photos]]/[[assetId=id]]/+page.ts';
import TagsPage from '../../../routes/(user)/tags/[[photos=photos]]/[[assetId=id]]/+page.svelte';
import { load as loadTags } from '../../../routes/(user)/tags/[[photos=photos]]/[[assetId=id]]/+page.ts';
import { albumsByTag } from './albums-by-tag.ts';

type Library = {
  trips: TagResponseDto;
  ski: TagResponseDto;
  alps: AlbumResponseDto;
  coast: AlbumResponseDto;
  garden: AlbumResponseDto;
  /** The albums on each tag, by tag id. */
  links: Map<string, Set<string>>;
};

// Trips/Ski is on Alps, Trips on Coast, nothing on Garden.
const test = base.extend<{ library: Library; openAlbum: (album: AlbumResponseDto) => Promise<void> }>({
  openAlbum: async ({ router, render, settle }, use) => {
    await use(async (album) => {
      await router.goto(Route.viewAlbum(album), { albumId: album.id });
      await render(AlbumPage, loadAlbum);
      await settle();
    });
  },
  library: async ({ data, api }, use) => {
    const { user } = data;
    const { album, tag } = factory;
    data.setPreferences(factory.preferences({ tags: { enabled: true, sidebarWeb: true } }));
    const trips = tag({ name: 'Trips', ownerId: user.id });
    const ski = tag({ name: 'Ski', value: 'Trips/Ski', parentId: trips.id, ownerId: user.id });
    const albumUsers = factory.albumUsers({ owner: user });
    const alps = album({ albumName: 'Alps', albumUsers });
    const coast = album({ albumName: 'Coast', albumUsers });
    const garden = album({ albumName: 'Garden', albumUsers });
    data.addTags([trips, ski]).addAlbums([alps, coast, garden]);
    const links = new Map([
      [ski.id, new Set([alps.id])],
      [trips.id, new Set([coast.id])],
    ]);
    api.on({
      getAllTags: () => ({ json: data.tagList().map((tag) => ({ ownerId: user.id, ...tag })) }),
      getTagAlbums: () => ({ json: [...links].map(([tagId, ids]) => ({ tagId, albumIds: [...ids] })) }),
      bulkTagAlbums: ({ body }) => {
        for (const tagId of body.tagIds) {
          links.set(tagId, new Set([...(links.get(tagId) ?? []), ...body.albumIds]));
        }
        return { json: { count: body.tagIds.length } };
      },
      bulkUntagAlbums: ({ body }) => {
        for (const tagId of body.tagIds) {
          for (const albumId of body.albumIds) {
            links.get(tagId)?.delete(albumId);
          }
        }
        return { json: { count: body.tagIds.length } };
      },
    });
    await use({ trips, ski, alps, coast, garden, links });
  },
});

// The unit tier loads no CSS, so the lazily mounted grid starts far below the fold.
const shownAlbums = () => {
  document.querySelector('[data-chunk="0"]')?.scrollIntoView();
  const cards = page.getByTestId('album-card').elements();
  return ['Alps', 'Coast', 'Garden'].filter((name) => cards.some((card) => card.textContent?.includes(name)));
};

// Without CSS the album's top bar lies over the tags, so the pointer cannot reach them.
const press = (button: Locator) => (button.element() as HTMLElement).click();

const pickTag = async (from: string, to: string) => {
  await page.getByRole('button', { name: from }).first().click();
  await page
    .getByRole('option', { name: to, exact: true })
    .or(page.getByRole('button', { name: to, exact: true }))
    .last()
    .click();
};

describe('albumsByTag', () => {
  it('finds the albums of the tags below a tag, but not of one that only starts the same', () => {
    const tag = (id: string, value: string) => factory.tag({ id, name: value, value });
    const found = albumsByTag(
      [tag('1', 'Trips'), tag('2', 'Trips/Ski'), tag('3', 'Tripsitter')],
      [
        { tagId: '2', albumIds: ['alps'] },
        { tagId: '3', albumIds: ['other'] },
      ],
    );

    expect(Object.fromEntries([...found].map(([id, albums]) => [id, [...albums]]))).toEqual({
      1: ['alps'],
      2: ['alps'],
      3: ['other'],
    });
  });
});

describe('albums page', () => {
  test('a parent tag finds the albums of its children, and stays on after a visit elsewhere', async ({
    library: _,
    render,
    settle,
  }) => {
    await render(AlbumsPage, loadAlbums);
    await settle();
    await expect.poll(shownAlbums).toEqual(['Alps', 'Coast', 'Garden']);

    await pickTag('all_tags', 'Trips');
    await expect.poll(shownAlbums).toEqual(['Alps', 'Coast']);

    await pickTag('Trips', 'Trips/Ski');
    await expect.poll(shownAlbums).toEqual(['Alps']);

    cleanup();
    await render(AlbumsPage, loadAlbums);
    await settle();
    await expect.poll(shownAlbums).toEqual(['Alps']);

    await pickTag('Trips/Ski', 'all_tags');
    await expect.poll(shownAlbums).toEqual(['Alps', 'Coast', 'Garden']);
  });

  test('the search box finds albums by the name of a tag', async ({ library: _, render, settle }) => {
    await render(AlbumsPage, loadAlbums);
    await settle();

    await page.getByPlaceholder('search_albums').first().fill('ski');

    await expect.poll(shownAlbums).toEqual(['Alps']);
  });

  test('has no tag filter while no album has a tag', async ({ library, render, settle }) => {
    library.links.clear();

    await render(AlbumsPage, loadAlbums);
    await settle();

    await expect.element(page.getByText('all_tags')).not.toBeInTheDocument();
  });
});

describe('album page', () => {
  test('shows the tags of the album and removes one', async ({ library, api, openAlbum, settle }) => {
    await openAlbum(library.alps);
    const tags = page.getByTestId('album-tags');
    await expect
      .element(tags.getByRole('link', { name: 'Trips/Ski' }))
      .toHaveAttribute('href', Route.tags({ path: 'Trips/Ski' }));

    press(tags.getByRole('button', { name: 'remove_tag' }));
    await settle();

    expect(api.bulkUntagAlbums).toHaveBeenCalledWith({
      body: { albumIds: [library.alps.id], tagIds: [library.ski.id] },
    });
    await expect.element(tags.getByRole('link')).not.toBeInTheDocument();
  });

  test('adds a tag that is typed for the first time', async ({ library, api, data, openAlbum, settle }) => {
    await openAlbum(library.garden);

    press(page.getByTestId('album-tags').getByRole('button', { name: 'add_tag' }));
    await page.getByRole('dialog').getByRole('combobox').fill('Home/Garden');
    await userEvent.keyboard('{Enter}');
    await settle();
    await page.getByRole('dialog').getByRole('button', { name: 'save_tags' }).click();
    await settle();

    const created = data.tagList().find(({ value }) => value === 'Home/Garden')!;
    expect(api.upsertTags).toHaveBeenCalledWith({ body: { tags: ['Home/Garden'] } });
    expect(api.bulkTagAlbums).toHaveBeenCalledWith({
      body: { albumIds: [library.garden.id], tagIds: [created.id] },
    });
    await expect.element(page.getByTestId('album-tags').getByRole('link', { name: 'Home/Garden' })).toBeVisible();
  });

  test('shows no tags while the user has tags turned off', async ({ library, data, openAlbum }) => {
    data.setPreferences(factory.preferences({ tags: { enabled: false, sidebarWeb: false } }));

    await openAlbum(library.alps);

    await expect.element(page.getByTestId('album-tags')).not.toBeInTheDocument();
  });
});

describe('tags page', () => {
  test('shows the albums of the tag and of those below it', async ({ library: _, router, render, settle }) => {
    await router.goto(Route.tags({ path: 'Trips' }));
    await render(TagsPage, loadTags);
    await settle();

    const albums = page.getByTestId('tagged-albums');
    await expect.element(albums.getByText('Alps')).toBeInTheDocument();
    await expect.element(albums.getByText('Coast')).toBeInTheDocument();
    await expect.element(albums.getByText('Garden')).not.toBeInTheDocument();
  });
});
