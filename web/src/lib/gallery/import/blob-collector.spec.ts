import { BlobCollector, NoRoomError } from '#lib/gallery/import/blob-collector.ts';
import { describeImportError } from '#lib/gallery/import/import-error.ts';
import type { MessageFormatter } from 'svelte-i18n';

const MB = 1024 * 1024;

describe('BlobCollector', () => {
  it('keeps every chunk in order across pieces', async () => {
    const content = new BlobCollector();
    for (let i = 0; i < 10; i++) {
      content.add(new Uint8Array(7 * MB).fill(i));
    }

    const blob = await content.toBlob();

    expect(blob.size).toBe(70 * MB);
    for (let i = 0; i < 10; i++) {
      const edges = [blob.slice(i * 7 * MB, i * 7 * MB + 1), blob.slice((i + 1) * 7 * MB - 1, (i + 1) * 7 * MB)];
      expect(new Uint8Array(await new Blob(edges).arrayBuffer())).toEqual(new Uint8Array([i, i]));
    }
  });

  it('says so when the browser could not keep the file', async () => {
    const content = new BlobCollector();
    content.add(new Uint8Array(33 * MB));
    vi.spyOn(Blob.prototype, 'arrayBuffer').mockRejectedValueOnce(new DOMException('', 'NotReadableError'));

    const error = await content.toBlob().catch((error: unknown) => error);

    expect(error).toBeInstanceOf(NoRoomError);
    expect(describeImportError(((key: string) => key) as MessageFormatter, error)).toBe('import_error_no_room');
  });
});
