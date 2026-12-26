import { BadRequestException, NotFoundException } from '@nestjs/common';
import { buffer } from 'node:stream/consumers';
import { StickerService } from 'src/gallery/services/sticker.service.js';
import type { ImmichStreamResponse } from 'src/utils/file.js';
import { authStub } from 'test/fixtures/auth.stub.js';
import { newUuid } from 'test/small.factory.js';
import { newTestService, type ServiceMocks } from 'test/utils.js';

/** 2 x 1 pixels: opaque red, and nothing. */
const png = 'iVBORw0KGgoAAAANSUhEUgAAAAIAAAABCAYAAAD0In+KAAAAD0lEQVR4nGP4z8AARAwMAAz8Af9c/RSVAAAAAElFTkSuQmCC';
const createdAt = new Date('2026-12-25T10:00:00.000Z');

describe(StickerService.name, () => {
  let sut: StickerService;
  let mocks: ServiceMocks;
  const id = newUuid();

  beforeEach(() => {
    ({ sut, mocks } = newTestService(StickerService));
  });

  it('lists only your own', async () => {
    mocks.imageAdjust.getStickers.mockResolvedValue([{ id, createdAt }]);

    await expect(sut.getAll(authStub.user1)).resolves.toEqual([{ id, createdAt: createdAt.toISOString() }]);
    expect(mocks.imageAdjust.getStickers).toHaveBeenCalledExactlyOnceWith(authStub.user1.user.id);
  });

  it('adds a picture', async () => {
    mocks.imageAdjust.getStickers.mockResolvedValue([]);
    mocks.imageAdjust.addSticker.mockResolvedValue({ id, createdAt });

    await expect(sut.create(authStub.user1, { picture: png })).resolves.toEqual({
      id,
      createdAt: createdAt.toISOString(),
    });
    expect(mocks.imageAdjust.addSticker).toHaveBeenCalledExactlyOnceWith(
      authStub.user1.user.id,
      Buffer.from(png, 'base64'),
      expect.any(Buffer),
    );
  });

  it.each([
    ['a file that is not a PNG', Buffer.alloc(100, 0xff)],
    ['an SVG', Buffer.from(`<svg>${' '.repeat(50)}</svg>`)],
    [
      'one that is too large',
      (() => {
        const file = Buffer.from(png, 'base64');
        file.writeUInt32BE(513, 16);
        return file;
      })(),
    ],
  ])('refuses %s', async (_, file) => {
    await expect(sut.create(authStub.user1, { picture: file.toString('base64') })).rejects.toThrow(BadRequestException);
    expect(mocks.imageAdjust.addSticker).not.toHaveBeenCalled();
  });

  it('stops at 200', async () => {
    mocks.imageAdjust.getStickers.mockResolvedValue(Array.from({ length: 200 }, () => ({ id: newUuid(), createdAt })));

    await expect(sut.create(authStub.user1, { picture: png })).rejects.toThrow('at most 200');
    expect(mocks.imageAdjust.addSticker).not.toHaveBeenCalled();
  });

  it('returns the picture', async () => {
    mocks.imageAdjust.getStickerPictures.mockResolvedValue([{ id, picture: Buffer.from(png, 'base64') }]);

    const response = (await sut.getPicture(authStub.user1, id)) as ImmichStreamResponse;

    expect(response.contentType).toBe('image/png');
    await expect(buffer(response.stream)).resolves.toEqual(Buffer.from(png, 'base64'));
    expect(mocks.imageAdjust.getStickerPictures).toHaveBeenCalledExactlyOnceWith(authStub.user1.user.id, [id]);
  });

  it("does not know someone else's", async () => {
    mocks.imageAdjust.getStickerPictures.mockResolvedValue([]);

    await expect(sut.getPicture(authStub.user1, id)).rejects.toThrow(NotFoundException);
  });

  it('deletes only your own', async () => {
    await sut.delete(authStub.user1, id);

    expect(mocks.imageAdjust.deleteSticker).toHaveBeenCalledExactlyOnceWith(authStub.user1.user.id, id);
  });
});
