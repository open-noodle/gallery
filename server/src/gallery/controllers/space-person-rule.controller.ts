import { Body, Controller, Delete, Get, Header, HttpCode, HttpStatus, Param, Post, Put, Query } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, Permission } from 'src/enum.js';
import {
  SpacePersonDecisionDto,
  SpacePersonDecisionsDto,
  SpacePersonMatchesDto,
  SpacePersonMatchesQueryDto,
  SpacePersonParamDto,
  SpacePersonProfilesDto,
  SpacePersonProfilesQueryDto,
  SpacePersonRuleDto,
  SpacePersonRuleRevisionDto,
  SpacePersonRuleSetDto,
} from 'src/gallery/dtos/space-person-rule.dto.js';
import { SpacePersonRuleService } from 'src/gallery/services/space-person-rule.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';

@ApiTags(ApiTag.SharedSpaces)
@Controller('shared-spaces/:spaceId/person-auto-add')
export class SpacePersonRuleController {
  constructor(private service: SpacePersonRuleService) {}

  @Get()
  @Authenticated({ permission: Permission.SharedSpaceAssetCreate })
  @Header('Cache-Control', 'private, no-store')
  @Endpoint({ summary: 'Read your person sharing rule', history: new HistoryBuilder().added('v1').beta('v1') })
  getSpacePersonRule(@Auth() auth: AuthDto, @Param() { spaceId }: SpacePersonParamDto): Promise<SpacePersonRuleDto> {
    return this.service.get(auth, spaceId);
  }

  @Get('people')
  @Authenticated({ permission: Permission.SharedSpaceAssetCreate })
  @Header('Cache-Control', 'private, no-store')
  @Endpoint({ summary: 'List your eligible personal profiles', history: new HistoryBuilder().added('v1').beta('v1') })
  listSpacePersonProfiles(
    @Auth() auth: AuthDto,
    @Param() { spaceId }: SpacePersonParamDto,
    @Query() dto: SpacePersonProfilesQueryDto,
  ): Promise<SpacePersonProfilesDto> {
    return this.service.profiles(auth, spaceId, dto);
  }

  @Put()
  @Authenticated({ permission: Permission.SharedSpaceAssetCreate })
  @Header('Cache-Control', 'private, no-store')
  @Endpoint({ summary: 'Activate your person sharing rule', history: new HistoryBuilder().added('v1').beta('v1') })
  setSpacePersonRule(
    @Auth() auth: AuthDto,
    @Param() { spaceId }: SpacePersonParamDto,
    @Body() dto: SpacePersonRuleSetDto,
  ): Promise<SpacePersonRuleDto> {
    return this.service.set(auth, spaceId, dto);
  }

  @Post('pause')
  @Authenticated({ permission: Permission.SharedSpaceAssetCreate })
  @Header('Cache-Control', 'private, no-store')
  @HttpCode(HttpStatus.OK)
  @Endpoint({ summary: 'Pause your person sharing rule', history: new HistoryBuilder().added('v1').beta('v1') })
  pauseSpacePersonRule(
    @Auth() auth: AuthDto,
    @Param() { spaceId }: SpacePersonParamDto,
    @Body() dto: SpacePersonRuleRevisionDto,
  ): Promise<SpacePersonRuleDto> {
    return this.service.pause(auth, spaceId, dto);
  }

  @Delete()
  @Authenticated({ permission: Permission.SharedSpaceAssetCreate })
  @Header('Cache-Control', 'private, no-store')
  @Endpoint({
    summary: 'Remove your person sharing rule without revoking published photos',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  deleteSpacePersonRule(
    @Auth() auth: AuthDto,
    @Param() { spaceId }: SpacePersonParamDto,
    @Body() dto: SpacePersonRuleRevisionDto,
  ): Promise<SpacePersonRuleDto> {
    return this.service.remove(auth, spaceId, dto);
  }

  @Get('matches')
  @Authenticated({ permission: Permission.SharedSpaceAssetCreate })
  @Header('Cache-Control', 'private, no-store')
  @Endpoint({
    summary: 'List private matches for review or explicit selection',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  listSpacePersonMatches(
    @Auth() auth: AuthDto,
    @Param() { spaceId }: SpacePersonParamDto,
    @Query() dto: SpacePersonMatchesQueryDto,
  ): Promise<SpacePersonMatchesDto> {
    return this.service.matches(auth, spaceId, dto);
  }

  @Post('decisions')
  @Authenticated({ permission: Permission.SharedSpaceAssetCreate })
  @Header('Cache-Control', 'private, no-store')
  @HttpCode(HttpStatus.OK)
  @Endpoint({
    summary: 'Approve or reject selected photos for this space',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  decideSpacePersonMatches(
    @Auth() auth: AuthDto,
    @Param() { spaceId }: SpacePersonParamDto,
    @Body() dto: SpacePersonDecisionDto,
  ): Promise<SpacePersonDecisionsDto> {
    return this.service.decide(auth, spaceId, dto);
  }
}
