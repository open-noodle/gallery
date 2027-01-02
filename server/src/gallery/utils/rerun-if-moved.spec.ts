import { Reflector } from '@nestjs/core';
import { OnJob } from 'src/decorators.js';
import { DatabaseLock, JobName, MetadataKey, QueueName } from 'src/enum.js';
import { RerunIfMoved, rerunIfMoved } from 'src/gallery/utils/rerun-if-moved.js';

type Row = { id: string; originalPath: string };

const oldPath = '/data/upload/IMG.jpg';
const newPath = '/data/library/IMG.jpg';

const error = new Error('ENOENT: no such file or directory');
const getById = vi.fn<(id: string) => Promise<Row | undefined>>();
const exists = vi.fn<(path: string) => Promise<boolean>>();
const withLock = vi.fn<(lock: DatabaseLock, callback: () => Promise<unknown>) => Promise<unknown>>();
const dependencies = {
  assetRepository: { getById },
  backendMedia: { exists },
  databaseRepository: { withLock },
  logger: { debug: vi.fn() },
};

/** The path that the asset's row names. */
const save = (originalPath: string) => getById.mockResolvedValue({ id: 'asset-1', originalPath });

/** What the one who holds the lock does before it gives it back. */
const whileLocked = (finish: () => void) =>
  withLock.mockImplementation((_, callback) => {
    finish();
    return callback();
  });

beforeEach(() => {
  vi.resetAllMocks();
  save(oldPath);
  exists.mockResolvedValue(false);
  whileLocked(() => {});
});

afterEach(() => {
  vi.useRealTimers();
});

describe(rerunIfMoved.name, () => {
  const read = vi.fn<(asset: Row | undefined) => Promise<string>>();
  const run = () => rerunIfMoved(dependencies as never, () => getById('asset-1'), read);

  it('should run once when that succeeds', async () => {
    read.mockResolvedValue('done');

    await expect(run()).resolves.toBe('done');

    expect(read).toHaveBeenCalledExactlyOnceWith({ id: 'asset-1', originalPath: oldPath });
    expect(getById).toHaveBeenCalledTimes(1);
  });

  // the storage template renames a file first and saves its path after that
  it('should load the asset and run again when the file has moved, also if that is only saved by then', async () => {
    read.mockRejectedValueOnce(error).mockResolvedValueOnce('done');
    whileLocked(() => save(newPath));

    await expect(run()).resolves.toBe('done');

    expect(read.mock.calls).toEqual([
      [{ id: 'asset-1', originalPath: oldPath }],
      [{ id: 'asset-1', originalPath: newPath }],
    ]);
    expect(withLock).toHaveBeenCalledExactlyOnceWith(DatabaseLock.StorageTemplateMigration, expect.any(Function));
  });

  // the one who holds the lock can be waiting for S3
  it.each([
    ['is still there', () => exists.mockResolvedValue(true)],
    ['cannot be asked about', () => exists.mockRejectedValue(new Error('S3 is away'))],
  ])('should fail at once, without waiting for the lock, when the file %s', async (_, arrange) => {
    read.mockRejectedValue(error);
    whileLocked(() => save(newPath));
    arrange();

    await expect(run()).rejects.toBe(error);

    expect(exists).toHaveBeenCalledExactlyOnceWith(oldPath);
    expect(read).toHaveBeenCalledTimes(1);
    expect(withLock).not.toHaveBeenCalled();
  });

  // it can take the one who holds it much longer to move another file
  it('should load the asset after ten seconds without the lock', async () => {
    vi.useFakeTimers();
    read.mockRejectedValueOnce(error).mockResolvedValueOnce('done');
    withLock.mockReturnValue(new Promise(() => {}));
    getById.mockResolvedValueOnce({ id: 'asset-1', originalPath: oldPath });
    save(newPath);

    const result = run();
    await vi.advanceTimersByTimeAsync(9999);
    expect(getById).toHaveBeenCalledTimes(1);
    await vi.advanceTimersByTimeAsync(1);

    await expect(result).resolves.toBe('done');
    expect(read).toHaveBeenLastCalledWith({ id: 'asset-1', originalPath: newPath });
  });

  it.each([
    ['its row still names the old path', () => {}],
    ['the asset is gone', () => getById.mockResolvedValue(undefined)],
    ['its row cannot be read', () => getById.mockRejectedValue(new Error('no connection'))],
  ])('should fail with the first error when the file is gone and %s', async (_, finish) => {
    read.mockRejectedValue(error);
    whileLocked(finish);

    await expect(run()).rejects.toBe(error);

    expect(read).toHaveBeenCalledTimes(1);
  });

  it('should not run a third time', async () => {
    const second = new Error('another error');
    read.mockRejectedValueOnce(error).mockRejectedValueOnce(second);
    whileLocked(() => save(newPath));

    await expect(run()).rejects.toBe(second);

    expect(read).toHaveBeenCalledTimes(2);
  });

  it('should leave an asset that is gone to the job, and fail with its error', async () => {
    getById.mockResolvedValue(undefined);
    read.mockRejectedValue(error);

    await expect(run()).rejects.toBe(error);

    expect(read).toHaveBeenCalledExactlyOnceWith(undefined);
    expect(exists).not.toHaveBeenCalled();
  });
});

describe(RerunIfMoved.name, () => {
  const run = vi.fn<(job: { id: string; source?: string }) => Promise<string>>();

  class Handler {
    constructor() {
      Object.assign(this, dependencies);
    }

    @OnJob({ name: JobName.AssetExtractMetadata, queue: QueueName.MetadataExtraction })
    @RerunIfMoved
    handle(job: { id: string; source?: string }) {
      return run(job);
    }
  }

  it('should run the whole job again when the file has moved', async () => {
    run.mockRejectedValueOnce(error).mockResolvedValueOnce('done');
    whileLocked(() => save(newPath));

    await expect(new Handler().handle({ id: 'asset-1', source: 'upload' })).resolves.toBe('done');

    expect(run.mock.calls).toEqual([[{ id: 'asset-1', source: 'upload' }], [{ id: 'asset-1', source: 'upload' }]]);
  });

  it('should leave a job for an asset that is gone to its handler', async () => {
    run.mockResolvedValue('nothing to do');
    getById.mockResolvedValue(undefined);

    await expect(new Handler().handle({ id: 'asset-1' })).resolves.toBe('nothing to do');
  });

  it('should leave the handler registered for its job', () => {
    expect(new Reflector().get(MetadataKey.JobConfig, Handler.prototype.handle)).toEqual({
      name: JobName.AssetExtractMetadata,
      queue: QueueName.MetadataExtraction,
    });
  });
});
