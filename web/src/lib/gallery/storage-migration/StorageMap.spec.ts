import StorageMap from '#lib/gallery/storage-migration/StorageMap.svelte';
import { GiB, stored, useEnglish } from '#lib/gallery/storage-migration/storage-migration.test-helpers.ts';
import { noFiles } from '#lib/gallery/storage-migration/storage-migration.ts';
import { StorageMigrationDirection } from '@immich/sdk';
import type { ComponentProps } from 'svelte';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';

const many = stored({ originals: 1000, thumbnails: 1500 }, 50 * GiB);
const few = stored({ originals: 1 }, GiB);

/** What the two tiles say: the disk, then S3. */
const renderMap = async (props: ComponentProps<typeof StorageMap>) => {
  await render(StorageMap, props);
  const [disk, , s3] = page.getByRole('region', { name: 'Where your files are' }).element().children;
  const getText = (tile: Element) => tile.textContent.replaceAll(/\s+/g, ' ').trim();
  return { disk: getText(disk), s3: getText(s3) };
};

describe('StorageMap', () => {
  useEnglish();

  it('marks S3 as the place for new uploads on the way there', async () => {
    const { disk, s3 } = await renderMap({ direction: StorageMigrationDirection.ToS3, onDisk: many, inS3: few });

    expect(disk).toBe('On disk 2,500 files 50 GiB of originals');
    expect(s3).toBe('In S3 New uploads go here 1 file 1 GiB of originals');
  });

  it('marks the disk on the way back', async () => {
    const { disk, s3 } = await renderMap({ direction: StorageMigrationDirection.ToDisk, onDisk: few, inS3: many });

    expect(disk).toBe('On disk New uploads go here 1 file 1 GiB of originals');
    expect(s3).toBe('In S3 2,500 files 50 GiB of originals');
  });

  it('says that S3 is not in use when the server saves to disk and has nothing there', async () => {
    const { s3 } = await renderMap({ direction: StorageMigrationDirection.ToDisk, onDisk: many, inS3: noFiles });

    expect(s3).toBe('In S3 Not in use S3 storage is not switched on');
  });

  it('can say that the files of external libraries are not in the count', async () => {
    const props = { direction: StorageMigrationDirection.ToS3, inS3: many, leavesOutExternal: true };

    const withFiles = await renderMap({ ...props, onDisk: few });
    expect(withFiles.disk).toBe('On disk 1 file 1 GiB of originals, not counting your external libraries');
  });

  it('leaves out the size of an empty disk', async () => {
    const props = { direction: StorageMigrationDirection.ToS3, inS3: many, leavesOutExternal: true };

    const { disk } = await renderMap({ ...props, onDisk: noFiles });
    expect(disk).toBe('On disk 0 files Not counting your external libraries');
  });
});
