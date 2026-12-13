import { BadRequestException, UnauthorizedException } from '@nestjs/common';
import { createHash } from 'node:crypto';
import { PassThrough, Readable, Writable } from 'node:stream';
import { AssetMediaStatus } from 'src/dtos/asset-media-response.dto.js';
import { JobName } from 'src/enum.js';
import { AssetRawUploadDto } from 'src/gallery/dtos/raw-upload.dto.js';
import { GalleryRawUploadService, RawUploadRequest } from 'src/gallery/services/raw-upload.service.js';
import { AssetMediaService } from 'src/services/asset-media.service.js';
import { factory } from 'test/small.factory.js';
import { automock } from 'test/utils.js';

const sha1 = (data: Buffer) => createHash('sha1').update(data).digest();

const body = (data: Buffer[], headers: Record<string, string> = {}) =>
  Object.assign(Readable.from(data), {
    headers: { 'content-type': 'application/octet-stream', ...headers },
  }) as unknown as RawUploadRequest;

describe(GalleryRawUploadService.name, () => {
  const assetMedia = automock(AssetMediaService, { args: [{ setContext: () => {} } as never], strict: false });
  const written: Buffer[] = [];
  const storage = {
    createWriteStream: vi.fn(
      () =>
        new Writable({
          write(chunk: Buffer, _encoding, done) {
            written.push(chunk);
            done();
          },
        }),
    ),
  };
  const jobs = { queue: vi.fn().mockResolvedValue(undefined) };
  const sut = new GalleryRawUploadService(
    assetMedia,
    storage as never,
    jobs as never,
    {
      setContext: () => {},
      error: () => {},
    } as never,
  );
  const dto = {
    filename: 'IMG_0001.HEIC',
    fileCreatedAt: new Date('2026-12-01T10:00:00Z'),
    fileModifiedAt: new Date('2026-12-01T10:00:01Z'),
  } as AssetRawUploadDto;
  const auth = factory.auth();
  const id = factory.uuid();

  beforeEach(() => {
    assetMedia.resetAllMocks();
    written.length = 0;
    vi.clearAllMocks();
    assetMedia.getUploadFolder.mockReturnValue('/upload/user/ab/cd');
    assetMedia.getUploadFilename.mockReturnValue('file.heic');
    assetMedia.canUploadFile.mockReturnValue(true);
    assetMedia.getUploadAssetIdByChecksum.mockResolvedValue(undefined);
    assetMedia.uploadAsset.mockResolvedValue({ id, status: AssetMediaStatus.CREATED });
  });

  it('hands the bytes, their digest and size to upstream upload', async () => {
    const parts = [Buffer.from('first part, '), Buffer.from('second part')];
    const whole = Buffer.concat(parts);
    const result = await sut.upload(auth, dto, body(parts));

    expect(result).toEqual({ id, status: AssetMediaStatus.CREATED, checksum: sha1(whole).toString('hex') });
    expect(Buffer.concat(written)).toEqual(whole);
    expect(assetMedia.uploadAsset).toHaveBeenCalledWith(
      auth,
      dto,
      expect.objectContaining({
        checksum: sha1(whole),
        size: whole.length,
        originalPath: '/upload/user/ab/cd/file.heic',
        originalName: 'IMG_0001.HEIC',
      }),
    );
    expect(assetMedia.canUploadFile).toHaveBeenCalledWith(
      expect.objectContaining({
        fieldName: 'assetData',
        file: expect.objectContaining({ originalName: 'IMG_0001.HEIC' }),
      }),
    );
  });

  it('answers a known checksum as a duplicate without reading the body', async () => {
    const data = Buffer.from('known');
    assetMedia.getUploadAssetIdByChecksum.mockResolvedValue({ id, status: AssetMediaStatus.DUPLICATE });
    const request = body([data], { 'x-immich-checksum': sha1(data).toString('base64') });

    await expect(sut.upload(auth, dto, request)).resolves.toEqual({
      id,
      status: AssetMediaStatus.DUPLICATE,
      checksum: sha1(data).toString('hex'),
    });
    expect(storage.createWriteStream).not.toHaveBeenCalled();
    expect(assetMedia.uploadAsset).not.toHaveBeenCalled();
  });

  it('refuses bytes that are not the checksum the client sent, and removes them', async () => {
    const request = body([Buffer.from('torn')], { 'x-immich-checksum': sha1(Buffer.from('whole')).toString('hex') });

    await expect(sut.upload(auth, dto, request)).rejects.toThrow(new BadRequestException('Checksum mismatch'));
    expect(assetMedia.uploadAsset).not.toHaveBeenCalled();
    expect(jobs.queue).toHaveBeenCalledWith({
      name: JobName.FileDelete,
      data: { files: ['/upload/user/ab/cd/file.heic'] },
    });
  });

  it('accepts bytes that match the checksum', async () => {
    const data = Buffer.from('whole');
    await expect(
      sut.upload(auth, dto, body([data], { 'x-immich-checksum': sha1(data).toString('hex') })),
    ).resolves.toEqual(expect.objectContaining({ status: AssetMediaStatus.CREATED }));
  });

  it('refuses an Exiv2 metadata blob, as the form upload does', async () => {
    const blob = Buffer.from([0xff, 0x01, 0x45, 0x78, 0x69, 0x76, 0x32, 0x00]);
    await expect(sut.upload(auth, dto, body([blob]))).rejects.toThrow('File is an Exiv2 metadata blob');
    expect(assetMedia.uploadAsset).not.toHaveBeenCalled();
  });

  it('refuses an empty body', async () => {
    await expect(sut.upload(auth, dto, body([]))).rejects.toThrow('File is empty');
    expect(assetMedia.uploadAsset).not.toHaveBeenCalled();
  });

  it('refuses a body the API has already parsed as a form or JSON', async () => {
    for (const type of ['multipart/form-data; boundary=x', 'application/json', 'application/x-www-form-urlencoded']) {
      await expect(sut.upload(auth, dto, body([Buffer.from('x')], { 'content-type': type }))).rejects.toThrow(
        'The body must be the file itself',
      );
    }
    expect(storage.createWriteStream).not.toHaveBeenCalled();
  });

  it('refuses a declared size beyond the quota before storing anything', async () => {
    const tight = factory.auth({ user: { quotaSizeInBytes: 100, quotaUsageInBytes: 90 } });
    await expect(sut.upload(tight, dto, body([Buffer.from('x')], { 'content-length': '11' }))).rejects.toThrow(
      'Quota has been exceeded!',
    );
    expect(storage.createWriteStream).not.toHaveBeenCalled();
    await expect(sut.upload(tight, dto, body([Buffer.from('x')], { 'content-length': '10' }))).resolves.toBeDefined();
  });

  it('refuses a file type the server does not take', async () => {
    assetMedia.canUploadFile.mockImplementation(() => {
      throw new BadRequestException('Unsupported file type IMG_0001.txt');
    });
    await expect(sut.upload(auth, { ...dto, filename: 'IMG_0001.txt' }, body([Buffer.from('x')]))).rejects.toThrow(
      'Unsupported file type',
    );
    expect(storage.createWriteStream).not.toHaveBeenCalled();
  });

  it('refuses a shared link that may not upload', async () => {
    const link = factory.auth({ sharedLink: { allowUpload: false } });
    await expect(sut.upload(link, dto, body([Buffer.from('x')]))).rejects.toThrow(UnauthorizedException);
  });

  it('removes what arrived when the sender goes away', async () => {
    const broken = Object.assign(new PassThrough(), { headers: { 'content-type': 'application/octet-stream' } });
    const pending = sut.upload(auth, dto, broken as unknown as RawUploadRequest);
    broken.write(Buffer.from('half'));
    broken.destroy(new Error('aborted'));
    await expect(pending).rejects.toThrow('aborted');
    expect(assetMedia.uploadAsset).not.toHaveBeenCalled();
    expect(jobs.queue).toHaveBeenCalledWith({
      name: JobName.FileDelete,
      data: { files: ['/upload/user/ab/cd/file.heic'] },
    });
  });
});
