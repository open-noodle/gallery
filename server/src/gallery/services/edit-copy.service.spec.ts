import { BadRequestException } from '@nestjs/common';
import { AssetEditAction } from 'src/dtos/editing.dto.js';
import { AssetType, AssetVisibility, JobName } from 'src/enum.js';
import { NEUTRAL_IMAGE_ADJUST } from 'src/gallery/dtos/image-adjust.dto.js';
import { EditCopyService } from 'src/gallery/services/edit-copy.service.js';
import type { Bitmap } from 'src/types.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { getForGenerateThumbnail } from 'test/mappers.js';
import { newUuid } from 'test/small.factory.js';
import { ServiceMocks, newTestService } from 'test/utils.js';

const checksum = Buffer.from('the copy');
const crop = { action: AssetEditAction.Crop, parameters: { x: 10, y: 10, width: 100, height: 50 } } as const;
const rotate = { action: AssetEditAction.Rotate, parameters: { angle: 90 } } as const;
const look = { ...NEUTRAL_IMAGE_ADJUST, warmth: 30, fade: 10 };

const bitmap = (overrides: Partial<Bitmap> = {}) =>
  ({ width: 400, height: 300, isTransparent: false, [Symbol.dispose]: () => {}, ...overrides }) as Bitmap;

describe(EditCopyService.name, () => {
  let sut: EditCopyService;
  let mocks: ServiceMocks;
  const auth = AuthFactory.create();
  const copyId = newUuid();
  let assets: Record<string, any>;

  const photo = (overrides: Record<string, unknown> = {}) => {
    const asset = {
      ...AssetFactory.from({ ownerId: auth.user.id, originalFileName: 'IMG_1.HEIC', ...overrides })
        .exif({ exifImageWidth: 400, exifImageHeight: 300, orientation: null, projectionType: null })
        .build(),
    };
    assets[asset.id] = asset;
    mocks.assetJob.getForGenerateThumbnailJob.mockResolvedValue(getForGenerateThumbnail(asset) as any);
    mocks.asset.getForEdit.mockResolvedValue({ ...asset, ...asset.exifInfo } as any);
    return asset;
  };

  beforeEach(() => {
    ({ sut, mocks } = newTestService(EditCopyService));
    assets = {};
    mocks.access.asset.checkOwnerAccess.mockImplementation((_, ids) => Promise.resolve(new Set(ids)));
    mocks.media.decodeImage.mockResolvedValue(bitmap());
    mocks.crypto.hashFile.mockResolvedValue(checksum);
    mocks.storage.stat.mockResolvedValue({ size: 1234 } as any);
    mocks.storage.unlink.mockResolvedValue();
    mocks.asset.getById.mockImplementation((id) => Promise.resolve(assets[id]) as any);
    mocks.asset.create.mockImplementation((asset) => {
      assets[copyId] = { ...asset, id: copyId, stackId: null, deletedAt: null, isEdited: false };
      return Promise.resolve(assets[copyId]) as any;
    });
    mocks.stack.create.mockResolvedValue({ id: 'new-stack' } as any);
  });

  it('draws what is on screen on the copy, and stores it for neither photo', async () => {
    const asset = photo();
    const ink = 'iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAYAAAD0In+KAAAAD0lEQVR4nGP4z8AARAwMAAz8Af9c/RSVAAAAAElFTkSuQmCC';
    const marks = [{ kind: 'pen' as const, color: '#ff0000', width: 8, opacity: 100, points: [0.1, 0.2, 0.3, 0.4] }];

    await sut.create(auth, asset.id, { markup: { marks, ink } });

    expect(mocks.media.generateThumbnail).toHaveBeenCalledWith(
      expect.anything(),
      expect.objectContaining({
        adjust: expect.objectContaining({ markup: { marks, highlight: null, ink: Buffer.from(ink, 'base64') } }),
      }),
      expect.any(String),
    );
    expect(mocks.imageAdjust.upsertMarkup).not.toHaveBeenCalled();
  });

  it('draws the edits and uploads the result as a new photo of the caller, leaving the original alone', async () => {
    const asset = photo();

    const edits = [crop, rotate];
    await expect(sut.create(auth, asset.id, { edits, adjust: look })).resolves.toEqual({
      id: copyId,
      stackId: 'new-stack',
    });

    expect(mocks.media.generateThumbnail).toHaveBeenCalledExactlyOnceWith(
      expect.anything(),
      expect.objectContaining({ format: 'jpeg', edits, adjust: expect.objectContaining({ warmth: 30, fade: 10 }) }),
      expect.stringMatching(/\.jpg$/),
    );
    expect(mocks.asset.create).toHaveBeenCalledExactlyOnceWith(
      expect.objectContaining({
        ownerId: auth.user.id,
        libraryId: null,
        checksum,
        originalFileName: 'IMG_1-edited.jpg',
        fileCreatedAt: asset.fileCreatedAt,
        visibility: AssetVisibility.Timeline,
      }),
    );
    expect(mocks.job.queue).toHaveBeenCalledExactlyOnceWith({
      name: JobName.AssetExtractMetadata,
      data: { id: copyId, source: 'upload' },
    });
    expect(mocks.assetEdit.replaceAll).not.toHaveBeenCalled();
    expect(mocks.imageAdjust.upsert).not.toHaveBeenCalled();
    expect(mocks.asset.update).not.toHaveBeenCalled();
  });

  it('stacks the copy under the original', async () => {
    const asset = photo();
    await sut.create(auth, asset.id, {});
    expect(mocks.stack.create).toHaveBeenCalledWith({ ownerId: auth.user.id }, [asset.id, copyId], auth.user.id);
  });

  it('adds the copy to the stack the original is in', async () => {
    const asset = photo({ stackId: 'its-stack' });
    await expect(sut.create(auth, asset.id, {})).resolves.toEqual({ id: copyId, stackId: 'its-stack' });
    expect(mocks.asset.update).toHaveBeenCalledExactlyOnceWith({ id: copyId, stackId: 'its-stack' });
    expect(mocks.stack.create).not.toHaveBeenCalled();
  });

  it("does not stack a copy of another member's photo, nor hide it as they do", async () => {
    const asset = photo({ ownerId: newUuid(), visibility: AssetVisibility.Archive });
    await expect(sut.create(auth, asset.id, {})).resolves.toEqual({ id: copyId, stackId: null });
    expect(mocks.asset.create).toHaveBeenCalledWith(
      expect.objectContaining({ ownerId: auth.user.id, visibility: AssetVisibility.Timeline }),
    );
    expect(mocks.stack.create).not.toHaveBeenCalled();
  });

  it('keeps a copy of a locked photo locked, outside any stack', async () => {
    const asset = photo({ visibility: AssetVisibility.Locked });
    await expect(sut.create(auth, asset.id, {})).resolves.toEqual({ id: copyId, stackId: null });
    expect(mocks.asset.create).toHaveBeenCalledWith(expect.objectContaining({ visibility: AssetVisibility.Locked }));
  });

  it('keeps a stored value the client does not send', async () => {
    const asset = photo();
    mocks.imageAdjust.get.mockResolvedValue({ ...NEUTRAL_IMAGE_ADJUST, vignette: 40 });
    await sut.create(auth, asset.id, { adjust: { exposure: 5, contrast: 0, saturation: 0, invert: false } });
    expect(mocks.media.generateThumbnail).toHaveBeenCalledWith(
      expect.anything(),
      expect.objectContaining({ adjust: expect.objectContaining({ exposure: 5, vignette: 40 }) }),
      expect.anything(),
    );
  });

  it('keeps transparency', async () => {
    const asset = photo({ originalFileName: 'logo.png' });
    mocks.media.decodeImage.mockResolvedValue(bitmap({ isTransparent: true }));
    await sut.create(auth, asset.id, {});
    expect(mocks.asset.create).toHaveBeenCalledWith(expect.objectContaining({ originalFileName: 'logo-edited.webp' }));
  });

  it('names a copy of a copy once', async () => {
    const asset = photo({ originalFileName: 'IMG_1-edited.jpg' });
    await sut.create(auth, asset.id, {});
    expect(mocks.asset.create).toHaveBeenCalledWith(expect.objectContaining({ originalFileName: 'IMG_1-edited.jpg' }));
  });

  describe('when the same copy was made before', () => {
    const existing = newUuid();
    beforeEach(() => {
      mocks.asset.getUploadAssetIdByChecksum.mockResolvedValue(existing);
    });

    it('answers with it, so a retry after a lost answer makes no second one', async () => {
      const asset = photo({ stackId: 'its-stack' });
      assets[existing] = { visibility: AssetVisibility.Timeline, stackId: 'its-stack', deletedAt: null };
      await expect(sut.create(auth, asset.id, {})).resolves.toEqual({ id: existing, stackId: 'its-stack' });
      expect(mocks.asset.create).not.toHaveBeenCalled();
      expect(mocks.storage.unlink).toHaveBeenCalledExactlyOnceWith(expect.stringMatching(/\.jpg$/));
    });

    it('stacks it when the first try got no further than the upload', async () => {
      const asset = photo();
      assets[existing] = { visibility: AssetVisibility.Timeline, stackId: null, deletedAt: null };
      await expect(sut.create(auth, asset.id, {})).resolves.toEqual({ id: existing, stackId: 'new-stack' });
    });

    it.each([
      { label: 'trashed', state: { deletedAt: new Date() } },
      { label: 'edited', state: { isEdited: true } },
      { label: 'archived', state: { visibility: AssetVisibility.Archive } },
    ])('makes a new one when that one has been $label since', async ({ state }) => {
      const asset = photo();
      assets[existing] = { visibility: AssetVisibility.Timeline, stackId: null, deletedAt: null, ...state };
      const other = Buffer.from('another');
      mocks.crypto.hashFile.mockResolvedValueOnce(checksum).mockResolvedValueOnce(other);
      await expect(sut.create(auth, asset.id, {})).resolves.toMatchObject({ id: copyId });
      expect(mocks.metadata.writeTags).toHaveBeenLastCalledWith(expect.anything(), {
        ImageUniqueID: expect.stringMatching(/^[\da-f]{32}$/),
      });
      expect(mocks.asset.create).toHaveBeenCalledWith(expect.objectContaining({ checksum: other }));
    });
  });

  it('removes the picture when it cannot be finished', async () => {
    const asset = photo();
    mocks.media.generateThumbnail.mockRejectedValue(new Error('disk full'));
    await expect(sut.create(auth, asset.id, {})).rejects.toThrow('disk full');
    expect(mocks.storage.unlink).toHaveBeenCalledExactlyOnceWith(expect.stringMatching(/\.jpg$/));
    expect(mocks.asset.create).not.toHaveBeenCalled();
  });

  describe('draws nothing', () => {
    afterEach(() => {
      expect(mocks.media.generateThumbnail).not.toHaveBeenCalled();
      expect(mocks.asset.create).not.toHaveBeenCalled();
    });

    it('without edit access', async () => {
      const asset = photo();
      mocks.access.asset.checkOwnerAccess.mockResolvedValue(new Set());
      await expect(sut.create(auth, asset.id, {})).rejects.toBeInstanceOf(BadRequestException);
    });

    it.each([
      { label: 'a video', overrides: { type: AssetType.Video }, message: 'Only images' },
      { label: 'a live photo', overrides: { livePhotoVideoId: newUuid() }, message: 'live photos' },
      { label: 'a GIF', overrides: { originalPath: '/data/a.gif' }, message: 'GIF' },
    ])('for $label', async ({ overrides, message }) => {
      const asset = photo(overrides);
      await expect(sut.create(auth, asset.id, {})).rejects.toThrow(message);
    });

    it.each([
      { label: 'outside the photo', edits: [{ ...crop, parameters: { x: 350, y: 0, width: 100, height: 50 } }] },
      { label: 'after another edit', edits: [rotate, crop] },
    ])('for a crop $label', async ({ edits }) => {
      const asset = photo();
      await expect(sut.create(auth, asset.id, { edits })).rejects.toThrow('Crop');
    });

    it('for a portrait blur without a depth map', async () => {
      const asset = photo();
      mocks.imageAdjust.getDepthMap.mockResolvedValue(undefined);
      await expect(sut.create(auth, asset.id, { adjust: { ...look, blur: 50 } })).rejects.toThrow('depth map');
    });
  });
});
