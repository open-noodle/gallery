/**
`BackendMediaServer.persistProfileImage` uploads the locally generated profile image to the S3 write backend. The key
it stores maps back to the same local path under the media location, which a later migration to disk writes again, so
a file removal still waiting in the job queue would delete the migrated file. The image is therefore removed during the
upload, as `persistFile` does, and nothing is queued.
*/
import { mkdtemp, readFile, rm, stat, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { Readable } from 'node:stream';
import { JobName } from 'src/enum.js';
import { BackendMediaServer } from 'src/gallery/utils/backend-media-server.js';
import { BaseService } from 'src/services/base.service.js';
import { StorageService } from 'src/services/storage.service.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

describe(`${BackendMediaServer.name} persistProfileImage`, () => {
  let sut: BackendMediaServer;
  let mocks: ServiceMocks;
  let folder: string;
  let objects: Map<string, string>;

  beforeEach(async () => {
    let service: BaseService;
    ({ sut: service, mocks } = newTestService(BaseService));
    sut = (service as any).backendMedia;
    folder = await mkdtemp(join(tmpdir(), 'gallery-profile-image-'));
    objects = new Map();
    mocks.storage.unlink.mockImplementation((path) => rm(path));
    vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({
      put: async (key: string, stream: Readable) => {
        objects.set(key, Buffer.concat(await stream.toArray()).toString());
      },
    } as never);
  });

  afterEach(async () => {
    vi.restoreAllMocks();
    await rm(folder, { recursive: true, force: true });
  });

  it('should upload the image, remove the local file itself and queue nothing', async () => {
    const localPath = join(folder, 'profile.webp');
    await writeFile(localPath, 'profile image');

    const key = await sut.persistProfileImage('user-1', localPath);

    expect(objects.get(key)).toBe('profile image');
    await expect(stat(localPath)).rejects.toMatchObject({ code: 'ENOENT' });
    expect(mocks.job.queue).not.toHaveBeenCalledWith(expect.objectContaining({ name: JobName.FileDelete }));
  });

  it('should keep the local file when the upload fails', async () => {
    const localPath = join(folder, 'profile.webp');
    await writeFile(localPath, 'profile image');
    vi.spyOn(StorageService, 'getWriteBackend').mockReturnValue({
      put: () => Promise.reject(new Error('upload failed')),
    } as never);

    await expect(sut.persistProfileImage('user-1', localPath)).rejects.toThrow('upload failed');

    await expect(readFile(localPath, 'utf8')).resolves.toBe('profile image');
  });
});
