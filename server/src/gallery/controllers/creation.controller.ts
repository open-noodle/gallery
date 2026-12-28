import { Body, Controller, Delete, Get, HttpCode, HttpStatus, Param, Post, Put } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, Permission } from 'src/enum.js';
import {
  CreationPreviewResponseDto,
  CreationRecipeDto,
  CreationResponseDto,
  CreationRuleCreateDto,
  CreationRuleResponseDto,
  CreationRuleUpdateDto,
  CreationUpdateDto,
} from 'src/gallery/dtos/creation.dto.js';
import { CreationService } from 'src/gallery/services/creation.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';
import { UUIDParamDto } from 'src/validation.js';

const history = () => new HistoryBuilder().added('v4').beta('v4');

// Creations sit beside the memories and show the same photos, so they take the permissions of a memory.
@ApiTags(ApiTag.Memories)
@Controller('creations')
export class CreationController {
  constructor(private service: CreationService) {}

  @Get()
  @Authenticated({ permission: Permission.MemoryRead })
  @Endpoint({
    summary: 'Retrieve creations',
    description:
      'What your rules suggest making of your photos, the newest first. Each is a recipe for the client to draw: nothing is stored until it is saved.',
    history: history(),
  })
  getCreations(@Auth() auth: AuthDto): Promise<CreationResponseDto[]> {
    return this.service.getAll(auth);
  }

  @Get('rules')
  @Authenticated({ permission: Permission.MemoryRead })
  @Endpoint({
    summary: 'Retrieve creation rules',
    description: 'The rules you wrote, then those everybody has.',
    history: history(),
  })
  getCreationRules(@Auth() auth: AuthDto): Promise<CreationRuleResponseDto[]> {
    return this.service.getRules(auth);
  }

  @Post('rules')
  @Authenticated({ permission: Permission.MemoryCreate })
  @Endpoint({
    summary: 'Create a creation rule',
    description: 'Write a rule of your own. It looks only at your own photos.',
    history: history(),
  })
  createCreationRule(@Auth() auth: AuthDto, @Body() dto: CreationRuleCreateDto): Promise<CreationRuleResponseDto> {
    return this.service.createRule(auth, dto);
  }

  @Post('rules/preview')
  @Authenticated({ permission: Permission.MemoryRead })
  @HttpCode(HttpStatus.OK)
  @Endpoint({
    summary: 'Try a creation rule',
    description: 'What a rule would have made of the last year. No photos when it would have made nothing.',
    history: history(),
  })
  previewCreationRule(@Auth() auth: AuthDto, @Body() dto: CreationRecipeDto): Promise<CreationPreviewResponseDto> {
    return this.service.preview(auth, dto);
  }

  @Put('rules/:id')
  @Authenticated({ permission: Permission.MemoryUpdate })
  @Endpoint({
    summary: 'Update a creation rule',
    description: 'Change a rule you wrote, or turn a fixed rule on or off.',
    history: history(),
  })
  updateCreationRule(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Body() dto: CreationRuleUpdateDto,
  ): Promise<CreationRuleResponseDto> {
    return this.service.updateRule(auth, id, dto);
  }

  @Delete('rules/:id')
  @Authenticated({ permission: Permission.MemoryDelete })
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Delete a creation rule',
    description: 'Delete a rule you wrote, with what it suggested. What you saved stays.',
    history: history(),
  })
  deleteCreationRule(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<void> {
    return this.service.deleteRule(auth, id);
  }

  @Put(':id')
  @Authenticated({ permission: Permission.MemoryUpdate })
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Answer a creation',
    description: 'Say that a creation was saved, or that it is not wanted. Either way it is not suggested again.',
    history: history(),
  })
  updateCreation(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto, @Body() dto: CreationUpdateDto): Promise<void> {
    return this.service.update(auth, id, dto);
  }
}
