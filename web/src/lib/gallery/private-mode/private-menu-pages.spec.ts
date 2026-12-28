// The selection menus that offer "Mark as private" / "Mark as not private" (specs/2026-12-27-private-mode-design.md,
// "Web": "Selection menu"). Rendering these pages takes most of the app, so this pins the one line each page carries;
// what the items do is tested in private-menu-items.spec.ts and private-mode-show.spec.ts.
import albums from '../../../routes/(user)/albums/[albumId=id]/[[photos=photos]]/[[assetId=id]]/+page.svelte?raw';
import archive from '../../../routes/(user)/archive/[[photos=photos]]/[[assetId=id]]/+page.svelte?raw';
import favorites from '../../../routes/(user)/favorites/[[photos=photos]]/[[assetId=id]]/+page.svelte?raw';
import person from '../../../routes/(user)/people/[personId]/[[photos=photos]]/[[assetId=id]]/+page.svelte?raw';
import photos from '../../../routes/(user)/photos/[[assetId=id]]/+page.svelte?raw';
import privatePhotos from './PrivatePhotosPage.svelte?raw';

const pages: Record<string, string> = { photos, albums, favorites, archive, person, privatePhotos };

describe('selection menus with the private-mode items', () => {
  it.each(Object.keys(pages))('%s renders PrivateMarkMenuItems inside its selection menu', (name) => {
    const source = pages[name];
    const menu = source.slice(source.indexOf('<ButtonContextMenu'), source.lastIndexOf('</ButtonContextMenu>'));
    expect(menu).toMatch(/<PrivateMarkMenuItems\b/);
  });
});
