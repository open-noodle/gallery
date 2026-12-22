import { Body, Controller, Get, HttpCode, HttpStatus, Post } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag } from 'src/enum.js';
import { SupporterKeyDto, SupporterStateResponseDto } from 'src/gallery/dtos/supporter.dto.js';
import { SupporterService } from 'src/gallery/services/supporter.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';

// specs/2026-12-21-supporter-program-design.md, "API". Every route answers 404 while GALLERY_SUPPORTER_ENABLED is off.
@ApiTags(ApiTag.Server)
@Controller('gallery/supporter')
export class SupporterController {
  constructor(private service: SupporterService) {}

  @Get()
  @Authenticated()
  @Endpoint({
    summary: 'Supporter corner state',
    description: "What the caller's supporter corner shows, and the checkout service to give through.",
    history: new HistoryBuilder().added('v4.0.0').alpha('v4.0.0'),
  })
  getSupporterState(@Auth() auth: AuthDto): Promise<SupporterStateResponseDto> {
    return this.service.getState(auth);
  }

  @Post('keys')
  @Authenticated()
  @HttpCode(HttpStatus.OK)
  @Endpoint({
    summary: 'Redeem a supporter key',
    description: 'Verifies a supporter key offline and stores it for this Gallery.',
    history: new HistoryBuilder().added('v4.0.0').alpha('v4.0.0'),
  })
  redeemSupporterKey(@Auth() auth: AuthDto, @Body() dto: SupporterKeyDto): Promise<SupporterStateResponseDto> {
    return this.service.redeem(auth, dto);
  }

  @Post('not-now')
  @Authenticated()
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Dismiss the supporter card for now',
    description: 'Shows the small card instead of the big one for 30 days, for the caller only.',
    history: new HistoryBuilder().added('v4.0.0').alpha('v4.0.0'),
  })
  supporterNotNow(@Auth() auth: AuthDto): Promise<void> {
    return this.service.notNow(auth);
  }

  @Post('opened')
  @Authenticated()
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Record that the supporter page was opened',
    description: 'Moves the caller to the next design when the page is opened on a later day than last time.',
    history: new HistoryBuilder().added('v4.0.0').alpha('v4.0.0'),
  })
  supporterOpened(@Auth() auth: AuthDto): Promise<void> {
    return this.service.opened(auth);
  }
}
