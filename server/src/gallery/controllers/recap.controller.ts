import { Controller, Get, Param } from '@nestjs/common';
import { ApiOkResponse, ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, Permission } from 'src/enum.js';
import { RecapListResponseDto, RecapResponseDto, RecapYearParamDto } from 'src/gallery/dtos/recap.dto.js';
import { RecapService } from 'src/gallery/services/recap.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';

@ApiTags(ApiTag.Memories)
@Controller('recaps')
export class RecapController {
  constructor(private service: RecapService) {}

  @Get()
  @Authenticated({ permission: Permission.MemoryRead })
  @ApiOkResponse({ type: RecapListResponseDto })
  @Endpoint({
    summary: 'List recaps',
    description: 'Return every year of the caller’s own timeline that has enough photos for a recap.',
    history: new HistoryBuilder().added('v6.0.0').alpha('v6.0.0'),
  })
  getRecaps(@Auth() auth: AuthDto): Promise<RecapListResponseDto> {
    return this.service.getAll(auth);
  }

  // before `:year`, which would otherwise answer it with a 400
  @Get('all-time')
  @Authenticated({ permission: Permission.MemoryRead })
  @ApiOkResponse({ type: RecapResponseDto })
  @Endpoint({
    summary: 'Get the all-time recap',
    description: 'Return the numbers and photos of the recap of the caller’s whole timeline, counted on request.',
    history: new HistoryBuilder().added('v6.0.0').alpha('v6.0.0'),
  })
  getAllTimeRecap(@Auth() auth: AuthDto): Promise<RecapResponseDto> {
    return this.service.getAllTime(auth);
  }

  @Get(':year')
  @Authenticated({ permission: Permission.MemoryRead })
  @ApiOkResponse({ type: RecapResponseDto })
  @Endpoint({
    summary: 'Get the recap of a year',
    description: 'Return the numbers and photos of one year of the caller’s timeline, counted on request.',
    history: new HistoryBuilder().added('v6.0.0').alpha('v6.0.0'),
  })
  getRecap(@Auth() auth: AuthDto, @Param() { year }: RecapYearParamDto): Promise<RecapResponseDto> {
    return this.service.getYear(auth, year);
  }
}
