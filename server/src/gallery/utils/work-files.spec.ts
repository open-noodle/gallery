import {
  atomicWorkPath,
  findWorkFilesInUse,
  isWorkFile,
  trimFramePath,
  trimWorkPath,
} from 'src/gallery/utils/work-files.js';

const uuid = '3f2b8c1e-6a4d-4e0b-9c57-1d2e3f4a5b6c';
const edited = '/data/encoded-video/user-id/as/se/asset-id_edited.mp4';
const now = Date.UTC(2026, 0, 1, 12);
const minutes = (count: number) => count * 60 * 1000;

const gone = () => Promise.reject(Object.assign(new Error('ENOENT'), { code: 'ENOENT' }));
const denied = () => Promise.reject(Object.assign(new Error('EACCES'), { code: 'EACCES' }));
const writtenAt = (mtimeMs: number) => () => Promise.resolve({ mtimeMs });

describe(isWorkFile.name, () => {
  it.each([
    { name: 'a video trim', path: trimWorkPath(edited) },
    { name: "a video trim's frame", path: trimFramePath(edited) },
    { name: 'an atomic write', path: atomicWorkPath('/data/thumbs/user-id/as/se/asset-id_preview.webp') },
    { name: 'an atomic write of a file with no extension', path: atomicWorkPath('/data/thumbs/user-id/as/se/file') },
  ])('recognises the work file of $name', ({ path }) => {
    expect(isWorkFile(path)).toBe(true);
  });

  it.each([
    edited,
    '/data/thumbs/user-id/as/se/asset-id_preview.webp',
    '/data/upload/user-id/as/se/holiday.tmp',
    '/data/library/admin/2026/video.tmp-1.mp4',
    `/data/library/admin/2026/${uuid}.jpg`,
    `/data/library/admin/2026/photo.${uuid}.tmp.d/inner.jpg`,
    `/data/encoded-video/user-id/as/se/asset-id_edited.mp4.frame-${uuid}.jpeg`,
  ])('does not take %s for a work file', (path) => {
    expect(isWorkFile(path)).toBe(false);
  });
});

describe(findWorkFilesInUse.name, () => {
  const workFile = `${edited}.tmp-${uuid}.mp4`;

  it('returns a work file written to within the last hour', async () => {
    await expect(findWorkFilesInUse([workFile], writtenAt(now - minutes(59)), now)).resolves.toEqual([workFile]);
  });

  it('returns a work file that is gone since the folder was listed', async () => {
    await expect(findWorkFilesInUse([workFile], gone, now)).resolves.toEqual([workFile]);
  });

  it('does not return a work file a crash left behind', async () => {
    await expect(findWorkFilesInUse([workFile], writtenAt(now - minutes(60)), now)).resolves.toEqual([]);
  });

  it('does not return a work file it cannot look at', async () => {
    await expect(findWorkFilesInUse([workFile], denied, now)).resolves.toEqual([]);
  });

  it('never looks at a file that is not a work file', async () => {
    const stat = vi.fn(writtenAt(now));

    await expect(findWorkFilesInUse([edited, '/data/library/admin/stray.mp4'], stat, now)).resolves.toEqual([]);
    expect(stat).not.toHaveBeenCalled();
  });

  it('does not return a work file left behind whose other Unicode form names no file', async () => {
    const composed = `/data/encoded-video/user-id/as/se/caf\u{E9}_edited.mp4.tmp-${uuid}.mp4`;
    const decomposed = composed.normalize('NFD');
    expect(decomposed).not.toBe(composed);
    const stat = (path: string) => (path === composed ? writtenAt(now - minutes(600))() : gone());

    await expect(findWorkFilesInUse([composed, decomposed], stat, now)).resolves.toEqual([]);
  });
});
