import { summarizeAlbums } from '#lib/gallery/import/takeout-albums.ts';
import { indexTakeoutTgz, releaseTakeoutTgz } from '#lib/gallery/import/takeout-tgz.ts';
import { combineTakeoutSources } from '#lib/utils/google-takeout-scanner.ts';

const encode = (text: string) => new TextEncoder().encode(text);

const header = (name: string, size: number, type = '0', { prefix = '', binarySize = false } = {}) => {
  const block = new Uint8Array(512);
  const put = (text: string, offset: number) => block.set(encode(text), offset);
  put(name, 0);
  put(`${size.toString(8).padStart(11, '0')}\0`, 124);
  if (binarySize) {
    block.fill(0, 124, 136);
    block[124] = 0x80;
    new DataView(block.buffer).setUint32(132, size);
  }
  put(`${(1_609_459_200).toString(8)}\0`, 136);
  put(type, 156);
  put('ustar\u{0}00', 257);
  put(prefix, 345);
  put(' '.repeat(8), 148);
  const checksum = block.reduce((sum, byte) => sum + byte, 0);
  put(`${checksum.toString(8).padStart(6, '0')}\0 `, 148);
  return block;
};
const padded = (content: Uint8Array) => {
  const blocks = new Uint8Array(Math.ceil(content.length / 512) * 512);
  blocks.set(content);
  return blocks;
};
const entry = (path: string, content: string | Uint8Array, options?: Parameters<typeof header>[3]) => {
  const bytes = typeof content === 'string' ? encode(content) : content;
  return [header(path, bytes.length, '0', options), padded(bytes)];
};
const special = (type: string, text: string) => [header('described', encode(text).length, type), padded(encode(text))];
const record = (text: string) => {
  const length = encode(text).length + 2;
  const total = length + String(length + String(length).length).length;
  return `${total} ${text}\n`;
};

const gzip = async (blocks: Uint8Array[]) => {
  const tar = new Blob([...blocks, new Uint8Array(1024)] as Uint8Array<ArrayBuffer>[]);
  return new File(
    [await new Response(tar.stream().pipeThrough(new CompressionStream('gzip'))).blob()],
    'takeout-001.tgz',
  );
};
const sidecar = (title: string) => JSON.stringify({ title, photoTakenTime: { timestamp: '1609459200' } });
const trip = 'Takeout/Google Photos/Trip';

const drawPhoto = async () => {
  const canvas = new OffscreenCanvas(300, 200);
  canvas.getContext('2d')!.fillRect(0, 0, 300, 200);
  const photo = await canvas.convertToBlob({ type: 'image/jpeg' });
  return new Uint8Array(await photo.arrayBuffer());
};

afterEach(() => releaseTakeoutTgz());

describe('indexTakeoutTgz', () => {
  it('lists photos and matches their sidecars', async () => {
    const onProgress = vi.fn();
    const archive = await gzip([
      header(`${trip}/`, 0, '5'),
      ...entry(`${trip}/metadata.json`, '{"title":"Trip"}'),
      ...entry(`${trip}/1.jpg`, 'first'),
      ...entry(`${trip}/1.jpg.json`, sidecar('1.jpg')),
      ...entry('Takeout/archive_browser.html', 'ignored'),
    ]);

    const { items, albums } = combineTakeoutSources([await indexTakeoutTgz(archive, { onProgress })]);

    expect(items).toHaveLength(1);
    expect(items[0]).toMatchObject({
      name: '1.jpg',
      size: 5,
      lastModified: 1_609_459_200_000,
      albumName: 'Trip',
      metadata: { dateTaken: new Date('2021-01-01T00:00:00Z') },
    });
    expect(albums.map(({ name }) => name)).toEqual(['Trip']);
    expect(onProgress.mock.lastCall).toEqual([{ done: archive.size, total: archive.size, mediaCount: 1 }]);
  });

  it('reads long names, long folders and sizes in every form', async () => {
    const long = `${trip}/${'ü'.repeat(80)}.jpg`;
    const archive = await gzip([
      ...special('x', record(`path=${long}`) + record('size=3') + record('mtime=1609459200.5')),
      header('cut-off.jpg', 0),
      padded(encode('pax')),
      ...special('L', `${trip}/${'n'.repeat(120)}.jpg\0`),
      ...entry('cut-off.jpg', 'gnu'),
      ...entry('b.jpg', 'prefix', { prefix: trip }),
      ...entry('./c.jpg', 'binary', { binarySize: true }),
    ]);

    const { media } = await indexTakeoutTgz(archive);

    expect(media.map(({ path }) => path)).toEqual([long, `${trip}/${'n'.repeat(120)}.jpg`, `${trip}/b.jpg`, 'c.jpg']);
    expect(media[0].lastModified).toBe(1_609_459_200_500);
    const files = await Promise.all(media.map(({ getFile }) => getFile()));
    const contents = await Promise.all(files.map((file) => file.text()));
    expect(contents).toEqual(['pax', 'gnu', 'prefix', 'binary']);
  });

  it('unpacks the archive once for photos read in order, and again to go back', async () => {
    const archive = await gzip(['1', '2', '3'].flatMap((name) => entry(`${trip}/${name}.jpg`, `photo ${name}`)));
    const { media } = await indexTakeoutTgz(archive);
    const open = vi.spyOn(archive, 'stream');
    const read = async (index: number) => {
      const file = await media[index].getFile();
      return [file.name, await file.text()];
    };

    expect(await read(0)).toEqual(['1.jpg', 'photo 1']);
    expect(await read(2)).toEqual(['3.jpg', 'photo 3']);
    expect(open.mock.calls).toHaveLength(1);

    expect(await Promise.all([read(1), read(0)])).toEqual([
      ['2.jpg', 'photo 2'],
      ['1.jpg', 'photo 1'],
    ]);
    expect(open.mock.calls).toHaveLength(3);
  });

  it('uses the first photo it can draw as the cover, without going back for it', async () => {
    const archive = await gzip([
      ...entry(`${trip}/1.jpg`, 'HEIC under another name'),
      ...entry(`${trip}/2.jpg`, await drawPhoto()),
      ...entry(`${trip}/2.jpg.json`, sidecar('2.jpg')),
      ...entry(`Takeout/Google Photos/Undrawable/3.jpg`, 'x'),
    ]);

    const albums = summarizeAlbums(combineTakeoutSources([await indexTakeoutTgz(archive)]));

    const covers = Object.fromEntries(albums.map(({ name, cover }) => [name, cover]));
    expect(covers.Trip?.name).toBe('2.jpg');
    expect(covers.Trip?.thumbnail?.type).toBe('image/jpeg');
    expect(covers.Undrawable).toBeUndefined();
  });

  it('rejects an archive that is cut off, damaged or something else', async () => {
    const whole = await gzip(entry(`${trip}/1.jpg`, 'x'.repeat(5000)));
    await expect(indexTakeoutTgz(new File([whole.slice(0, whole.size / 2)], 'cut.tgz'))).rejects.toThrow();
    await expect(indexTakeoutTgz(new File(['not gzip'], 'text.tgz'))).rejects.toThrow();
    const notTar = await gzip([encode('no tar in here '.repeat(100))]);
    await expect(indexTakeoutTgz(notTar)).rejects.toThrow('Not a tar archive');
    const shortEntry = await gzip([header(`${trip}/1.jpg`, 100_000)]);
    await expect(indexTakeoutTgz(shortEntry)).rejects.toThrow('ends in the middle');
  });

  it('stops when it is aborted', async () => {
    const archive = await gzip(['1', '2'].flatMap((name) => entry(`${trip}/${name}.jpg`, name)));
    const controller = new AbortController();
    const indexing = indexTakeoutTgz(archive, {
      signal: controller.signal,
      onProgress: () => controller.abort(new Error('removed')),
    });
    await expect(indexing).rejects.toThrow();
  });
});
