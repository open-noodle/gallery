import {
  findMissingParts,
  normalizeTakeoutPath,
  readPickedFiles,
  readPickedFolder,
} from '#lib/gallery/import/takeout-sources.ts';

const inFolder = (path: string) => {
  const file = new File(['x'], path.split('/').at(-1)!);
  Object.defineProperty(file, 'webkitRelativePath', { value: path });
  return file;
};

describe('normalizeTakeoutPath', () => {
  it.each([
    ['Takeout/Google Photos/Trip/a.jpg', 'the Takeout folder itself'],
    ['/Takeout/Google Photos/Trip/a.jpg', 'a dropped folder'],
    ['Downloads/export/Takeout/Google Photos/Trip/a.jpg', 'a parent folder'],
    ['Takeout 2/Google Photos/Trip/a.jpg', 'a second part extracted on macOS'],
    ['Takeout (1)/Google Photos/Trip/a.jpg', 'a second part extracted on Windows'],
    ['takeout-001/Takeout/Google Photos/Trip/a.jpg', 'a folder named after its zip'],
    ['Google Photos/Trip/a.jpg', 'the Google Photos folder'],
  ])('finds the album in %s (%s)', (path) => {
    expect(normalizeTakeoutPath(path)).toBe('Takeout/Google Photos/Trip/a.jpg');
  });

  it('does not invent an album for a single album folder', () => {
    expect(normalizeTakeoutPath('Trip/a.jpg')).toBe('Trip/a.jpg');
  });
});

describe('picking files', () => {
  it('makes one source per archive and reports what it cannot read', () => {
    const names = ['takeout-1.zip', 'takeout-2.ZIP', 'takeout-3.tgz', 'takeout-4.tar.gz', 'takeout-5.rar'];
    const files = names.map((name) => new File([], name));
    const { sources, unsupported } = readPickedFiles(files);
    expect(sources.map(({ kind, name }) => [kind, name])).toEqual([
      ['zip', 'takeout-1.zip'],
      ['zip', 'takeout-2.ZIP'],
      ['tgz', 'takeout-3.tgz'],
      ['tgz', 'takeout-4.tar.gz'],
    ]);
    expect(unsupported).toEqual(['takeout-5.rar']);
  });

  it('makes a picked folder one source, however many files it holds', async () => {
    const { sources } = readPickedFolder([
      inFolder('Takeout/Google Photos/A/metadata.json'),
      inFolder('Takeout/Google Photos/A/IMG_1.jpg'),
      inFolder('Takeout/Google Photos/B/metadata.json'),
      inFolder('Takeout/Google Photos/B/IMG_1.jpg'),
      inFolder('Takeout/archive_browser.html'),
    ]);
    expect(sources).toHaveLength(1);
    const [source] = sources;
    expect(source).toMatchObject({ kind: 'folder', name: 'Takeout' });
    const files = 'load' in source ? await source.load() : [];
    expect(files.map(({ path }) => path)).toEqual([
      'Takeout/Google Photos/A/IMG_1.jpg',
      'Takeout/Google Photos/B/IMG_1.jpg',
    ]);
  });

  it('finds the archives in a folder of downloads', () => {
    const { sources } = readPickedFolder([inFolder('Downloads/takeout-1.zip'), inFolder('Downloads/takeout-2.tgz')]);
    expect(sources.map(({ kind }) => kind)).toEqual(['zip', 'tgz']);
  });

  it('adds nothing when the picker is cancelled', () => {
    expect(readPickedFolder([]).sources).toEqual([]);
  });
});

describe('findMissingParts', () => {
  const part = (number: string) => `takeout-20261220T101500Z-${number}.zip`;

  it('names the gaps in one export', () => {
    expect(findMissingParts([part('002'), part('005')])).toEqual([part('001'), part('003'), part('004')]);
  });

  it('accepts a complete export, repeated downloads and other names', () => {
    expect(findMissingParts([part('001'), 'takeout-20261220T101500Z-002 (1).zip', 'photos.zip'])).toEqual([]);
  });

  it('names a missing .tgz, and does not mix the formats', () => {
    expect(findMissingParts(['takeout-20261220T101500Z-1-002.tgz', part('001')])).toEqual([
      'takeout-20261220T101500Z-1-001.tgz',
    ]);
  });

  it('keeps separate exports apart', () => {
    expect(findMissingParts([part('001'), 'takeout-20250101T000000Z-1-002.zip'])).toEqual([
      'takeout-20250101T000000Z-1-001.zip',
    ]);
  });
});
