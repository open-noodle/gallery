import { Body, Controller, Delete, Get, HttpCode, HttpStatus, Next, Param, Post, Res } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import type { NextFunction, Response } from 'express';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, Permission } from 'src/enum.js';
import { StickerCreateDto, StickerResponseDto } from 'src/gallery/dtos/sticker.dto.js';
import { StickerService } from 'src/gallery/services/sticker.service.js';
import { Auth, Authenticated, FileResponse } from 'src/middleware/auth.guard.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { sendFile } from 'src/utils/file.js';
import { UUIDParamDto } from 'src/validation.js';

@ApiTags(ApiTag.Users)
@Controller('stickers')
export class StickerController {
  constructor(
    private service: StickerService,
    private logger: LoggingRepository,
  ) {}

  @Get()
  @Authenticated({ permission: Permission.UserPreferenceRead })
  @Endpoint({
    summary: 'List your own stickers',
    description: 'The pictures you uploaded to use as stickers in the photo editor and on collages, the newest first.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  getStickers(@Auth() auth: AuthDto): Promise<StickerResponseDto[]> {
    return this.service.getAll(auth);
  }

  @Post()
  @Authenticated({ permission: Permission.UserPreferenceUpdate })
  @Endpoint({
    summary: 'Upload a sticker',
    description: 'Adds a picture to your own stickers. The same picture again is the sticker that is there already.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  createSticker(@Auth() auth: AuthDto, @Body() dto: StickerCreateDto): Promise<StickerResponseDto> {
    return this.service.create(auth, dto);
  }

  @Get(':id')
  @FileResponse()
  @Authenticated({ permission: Permission.UserPreferenceRead })
  @Endpoint({
    summary: 'Retrieve the picture of a sticker',
    description: 'Returns one of your own stickers as a PNG.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  async getStickerPicture(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Res() res: Response,
    @Next() next: NextFunction,
  ) {
    await sendFile(res, next, () => this.service.getPicture(auth, id), this.logger);
  }

  @Delete(':id')
  @Authenticated({ permission: Permission.UserPreferenceUpdate })
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Delete a sticker',
    description: 'Removes a picture from your own stickers. Photos it is on keep it.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  deleteSticker(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<void> {
    return this.service.delete(auth, id);
  }
}
