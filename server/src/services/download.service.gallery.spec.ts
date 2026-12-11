import { Readable } from 'node:stream';
import { vitest } from 'vitest';
import { DownloadService } from 'src/services/download.service.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { authStub } from 'test/fixtures/auth.stub.js';
import { newTestService } from 'test/utils.js';

const setupArchive = () => {
  const { sut, mocks } = newTestService(DownloadService);
  const asset = AssetFactory.create();
  mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set([asset.id]));
  mocks.asset.getForOriginals.mockResolvedValue([asset]);
  mocks.storage.createZipStream.mockReturnValue({
    addFile: vitest.fn(),
    finalize: vitest.fn(),
    stream: new Readable(),
  });
  return { sut, asset };
};

describe('DownloadService archive Content-Disposition', () => {
  it.each([
    ['Summer 2026', 'Summer%202026.zip'],
    ["Mom's album (part 1)*", 'Mom%27s%20album%20%28part%201%29%2A.zip'],
    ['Fête à Zürich', 'F%C3%AAte%20%C3%A0%20Z%C3%BCrich.zip'],
  ])('percent-encodes the archive name %s', async (archiveName, encoded) => {
    const { sut, asset } = setupArchive();

    const archive = await sut.downloadArchive(authStub.admin, { assetIds: [asset.id], archiveName });

    expect(archive.disposition).toBe(`attachment; filename*=UTF-8''${encoded}`);
  });

  it('sets no disposition without an archive name', async () => {
    const { sut, asset } = setupArchive();

    const archive = await sut.downloadArchive(authStub.admin, { assetIds: [asset.id] });

    expect(archive.disposition).toBeUndefined();
  });
});
