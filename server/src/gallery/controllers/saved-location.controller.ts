import { Body, Controller, Delete, Get, HttpCode, HttpStatus, Param, Post, Put, Query } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import {
  CreateSavedLocationDto,
  mapSavedLocation,
  ProximityQueryDto,
  SavedLocationResponseDto,
  UpdateSavedLocationDto,
} from 'src/gallery/dtos/saved-location.dto.js';
import { SavedLocationService } from 'src/gallery/services/saved-location.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';
import { UUIDParamDto } from 'src/validation.js';

@ApiTags('SavedLocations')
@Controller('saved-locations')
export class SavedLocationController {
  constructor(private service: SavedLocationService) {}

  @Post()
  @Authenticated()
  @Endpoint({
    summary: 'Create a saved location',
    description: 'Create a new saved location for the authenticated user.',
    history: new HistoryBuilder().added('v1'),
  })
  async create(@Auth() auth: AuthDto, @Body() dto: CreateSavedLocationDto): Promise<SavedLocationResponseDto> {
    const res = await this.service.create(auth.user.id, dto);
    return mapSavedLocation(res);
  }

  @Get()
  @Authenticated()
  @Endpoint({
    summary: 'Get all saved locations',
    description: 'Retrieve all saved locations for the authenticated user.',
    history: new HistoryBuilder().added('v1'),
  })
  async getAll(@Auth() auth: AuthDto): Promise<SavedLocationResponseDto[]> {
    const list = await this.service.getAll(auth.user.id);
    return list.map(mapSavedLocation);
  }

  @Get('proximity')
  @Authenticated()
  @Endpoint({
    summary: 'Find saved locations by proximity',
    description: 'Find all saved locations whose radius covers the given GPS point.',
    history: new HistoryBuilder().added('v1'),
  })
  async findByProximity(
    @Auth() auth: AuthDto,
    @Query() dto: ProximityQueryDto,
  ): Promise<SavedLocationResponseDto[]> {
    const list = await this.service.findByProximity(auth.user.id, dto.latitude, dto.longitude);
    return list.map(mapSavedLocation);
  }

  @Put(':id')
  @Authenticated()
  @Endpoint({
    summary: 'Update a saved location',
    description: 'Update an existing saved location by ID.',
    history: new HistoryBuilder().added('v1'),
  })
  async update(
    @Auth() auth: AuthDto,
    @Param() { id }: UUIDParamDto,
    @Body() dto: UpdateSavedLocationDto,
  ): Promise<SavedLocationResponseDto> {
    const res = await this.service.update(id, auth.user.id, dto);
    return mapSavedLocation(res);
  }

  @Delete(':id')
  @Authenticated()
  @HttpCode(HttpStatus.NO_CONTENT)
  @Endpoint({
    summary: 'Delete a saved location',
    description: 'Delete a saved location by ID.',
    history: new HistoryBuilder().added('v1'),
  })
  delete(@Auth() auth: AuthDto, @Param() { id }: UUIDParamDto): Promise<void> {
    return this.service.delete(id, auth.user.id);
  }
}
