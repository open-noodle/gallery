// The selection menus that offer "Mark as private" / "Mark as not private" (specs/2026-12-27-private-mode-design.md,
// "Web": "Selection menu"). Rendering these pages takes most of the app, so this pins the one line each page carries
// (the Spaces pages get it from SelectionToolbar); what the items do is tested in private-menu-items.spec.ts and
// private-mode-show.spec.ts.
import selectionToolbar from '#lib/components/timeline/SelectionToolbar.svelte?raw';
import albums from '../../../routes/(user)/albums/[albumId=id]/[[photos=photos]]/[[assetId=id]]/+page.svelte?raw';
import archive from '../../../routes/(user)/archive/[[photos=photos]]/[[assetId=id]]/+page.svelte?raw';
import favorites from '../../../routes/(user)/favorites/[[photos=photos]]/[[assetId=id]]/+page.svelte?raw';
import person from '../../../routes/(user)/people/[personId]/[[photos=photos]]/[[assetId=id]]/+page.svelte?raw';
import photos from '../../../routes/(user)/photos/[[assetId=id]]/+page.svelte?raw';
import privatePhotos from './PrivatePhotosPage.svelte?raw';

const pages: Record<string, string> = { photos, albums, favorites, archive, person, privatePhotos, selectionToolbar };

describe('selection menus with the private-mode items', () => {
  it.each(Object.keys(pages))('%s renders PrivateMarkMenuItems inside its selection menu', (name) => {
    let source = pages[name];
    for (let previous = ''; previous !== source;) {
      previous = source;
      source = source.replaceAll(/<!--[\s\S]*?-->/g, '');
    }
    const menus = source.match(/<ButtonContextMenu\b[\s\S]*?<\/ButtonContextMenu>/g) ?? [];
    expect(menus.some((menu) => /<PrivateMarkMenuItems\b/.test(menu))).toBe(true);
  });
});
