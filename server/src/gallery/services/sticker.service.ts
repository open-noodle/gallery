import { BadRequestException, Injectable, NotFoundException } from '@nestjs/common';
import { Readable } from 'node:stream';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { CacheControl } from 'src/enum.js';
import {
  MAX_STICKERS,
  MAX_STICKER_EDGE,
  type StickerCreateDto,
  type StickerResponseDto,
} from 'src/gallery/dtos/sticker.dto.js';
import { readPng } from 'src/gallery/utils/markup.js';
import { BaseService } from 'src/services/base.service.js';
import { ImmichStreamResponse, type ImmichMediaResponse } from 'src/utils/file.js';

type Sticker = { id: string; createdAt: Date };

const mapSticker = ({ id, createdAt }: Sticker): StickerResponseDto => ({ id, createdAt: createdAt.toISOString() });

/** The pictures someone uploaded to use as stickers. Everybody has their own, and sees only those. */
@Injectable()
export class StickerService extends BaseService {
  async getAll(auth: AuthDto): Promise<StickerResponseDto[]> {
    const stickers = await this.imageAdjustRepository.getStickers(auth.user.id);
    return stickers.map((sticker) => mapSticker(sticker));
  }

  async create(auth: AuthDto, dto: StickerCreateDto): Promise<StickerResponseDto> {
    const picture = readPng('picture', dto.picture, MAX_STICKER_EDGE);
    const stickers = await this.imageAdjustRepository.getStickers(auth.user.id);
    if (stickers.length >= MAX_STICKERS) {
      throw new BadRequestException(`You can have at most ${MAX_STICKERS} stickers`);
    }
    const checksum = this.cryptoRepository.hashSha1(picture);
    return mapSticker(await this.imageAdjustRepository.addSticker(auth.user.id, picture, checksum));
  }

  async getPicture(auth: AuthDto, id: string): Promise<ImmichMediaResponse> {
    const [sticker] = await this.imageAdjustRepository.getStickerPictures(auth.user.id, [id]);
    if (!sticker) {
      throw new NotFoundException('Sticker not found');
    }
    return new ImmichStreamResponse({
      stream: Readable.from(sticker.picture),
      length: sticker.picture.length,
      contentType: 'image/png',
      cacheControl: CacheControl.PrivateWithCache,
    });
  }

  async delete(auth: AuthDto, id: string): Promise<void> {
    await this.imageAdjustRepository.deleteSticker(auth.user.id, id);
  }
}
