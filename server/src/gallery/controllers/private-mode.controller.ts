import { Body, Controller, Get, Param, Post, Put } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, Permission } from 'src/enum.js';
import {
  PrivateModeAlbumResponseDto,
  PrivateModeReleaseDto,
  PrivateModeResponseDto,
  PrivateModeUnlockDto,
  PrivateModeUpdateDto,
} from 'src/gallery/dtos/private-mode.dto.js';
import { PrivateModeService } from 'src/gallery/services/private-mode.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';
import { UUIDParamDto } from 'src/validation.js';

// Private mode's own state (specs/2026-12-27-private-mode-design.md). Marking photos is `PUT /assets/private` in
// GalleryAssetController.
@ApiTags(ApiTag.Authentication)
@Controller('private-mode')
export class PrivateModeController {
  constructor(private service: PrivateModeService) {}

  @Get()
  @Authenticated({ permission: Permission.UserPreferenceRead })
  @Endpoint({
    summary: 'Get private mode',
    description:
      'Whether private mode is on for the user, how long an unlock lasts, whether this session shows private photos and until when, and how many photos are private.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  getPrivateMode(@Auth() auth: AuthDto): Promise<PrivateModeResponseDto> {
    return this.service.getState(auth);
  }

  @Put()
  @Authenticated({ permission: Permission.UserPreferenceUpdate })
  @Endpoint({
    summary: 'Update private mode',
    description:
      'Turn private mode on (needs a PIN) or off (refused while photos are private), or choose how long an unlock lasts, within the limit the server allows.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  updatePrivateMode(@Auth() auth: AuthDto, @Body() dto: PrivateModeUpdateDto): Promise<PrivateModeResponseDto> {
    return this.service.update(auth, dto);
  }

  @Post('unlock')
  @Authenticated()
  @Endpoint({
    summary: 'Show private photos',
    description:
      'Show private photos in this session for the chosen time, with the Locked Folder PIN. Only a login session can unlock; API keys and shared links never see private photos.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  unlockPrivateMode(@Auth() auth: AuthDto, @Body() dto: PrivateModeUnlockDto): Promise<PrivateModeResponseDto> {
    return this.service.unlock(auth, dto);
  }

  @Post('lock')
  @Authenticated()
  @Endpoint({
    summary: 'Hide private photos',
    description: 'Hide private photos in this session again.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  lockPrivateMode(@Auth() auth: AuthDto): Promise<PrivateModeResponseDto> {
    return this.service.lock(auth);
  }

  @Get('albums/:id')
  @Authenticated({ permission: Permission.AlbumRead })
  @Endpoint({
    summary: 'Count private photos in an album',
    description:
      "How many of the user's own private photos are in the album, which a shared link to it and the users it is shared with never see. Only a login session gets it.",
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  getAlbumPrivateCount(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<PrivateModeAlbumResponseDto> {
    return this.service.getAlbumPrivateCount(auth, id);
  }

  @Post('release')
  @Authenticated({ permission: Permission.UserPreferenceUpdate })
  @Endpoint({
    summary: 'Release every private photo',
    description:
      'Mark every private photo of the user as not private, or move them all to the Locked Folder; turning private mode off needs one of the two first. The session must be unlocked.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  releasePrivatePhotos(@Auth() auth: AuthDto, @Body() dto: PrivateModeReleaseDto): Promise<PrivateModeResponseDto> {
    return this.service.release(auth, dto);
  }
}
