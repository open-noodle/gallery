import { BlobCollector, NoRoomError } from '#lib/gallery/import/blob-collector.ts';
import { describeImportError } from '#lib/gallery/import/import-error.ts';
import type { MessageFormatter } from 'svelte-i18n';

const MB = 1024 * 1024;

describe('BlobCollector', () => {
  afterEach(() => {
    vi.restoreAllMocks();
  });

  it('keeps every chunk in order across pieces', async () => {
    const content = new BlobCollector();
    for (let i = 0; i < 10; i++) {
      await content.add(new Uint8Array(7 * MB).fill(i));
    }

    const blob = await content.toBlob();

    expect(blob.size).toBe(70 * MB);
    for (let i = 0; i < 10; i++) {
      const edges = [blob.slice(i * 7 * MB, i * 7 * MB + 1), blob.slice((i + 1) * 7 * MB - 1, (i + 1) * 7 * MB)];
      expect(new Uint8Array(await new Blob(edges).arrayBuffer())).toEqual(new Uint8Array([i, i]));
    }
  });

  it('offers a piece again that the browser had no room for yet', async () => {
    const read = vi.spyOn(Blob.prototype, 'arrayBuffer');
    read.mockRejectedValueOnce(new DOMException('', 'NotReadableError'));
    read.mockRejectedValueOnce(new DOMException('', 'NotReadableError'));
    const content = new BlobCollector();
    await content.add(new Uint8Array(32 * MB).fill(1));
    expect(read).toHaveBeenCalledTimes(3);
    await content.add(new Uint8Array(3).fill(2));

    const blob = await content.toBlob();

    expect(blob.size).toBe(32 * MB + 3);
    expect(new Uint8Array(await blob.slice(32 * MB - 1).arrayBuffer())).toEqual(new Uint8Array([1, 2, 2, 2]));
  });

  it('notices when the disk filled up after the pieces were stored', async () => {
    const content = new BlobCollector();
    await content.add(new Uint8Array(32 * MB));
    vi.spyOn(Blob.prototype, 'arrayBuffer').mockRejectedValue(new DOMException('', 'NotReadableError'));

    await expect(content.toBlob()).rejects.toBeInstanceOf(NoRoomError);
  });

  it('says so when the browser could not keep the file', async () => {
    const content = new BlobCollector();
    vi.spyOn(Blob.prototype, 'arrayBuffer').mockRejectedValue(new DOMException('', 'NotReadableError'));
    let now = 0;
    vi.spyOn(performance, 'now').mockImplementation(() => (now += 10_000));

    const error = await content.add(new Uint8Array(33 * MB)).catch((error: unknown) => error);

    expect(error).toBeInstanceOf(NoRoomError);
    expect(describeImportError(((key: string) => key) as MessageFormatter, error)).toBe('import_error_no_room');
  });
});
