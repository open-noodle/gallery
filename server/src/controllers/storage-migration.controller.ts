import { Body, Controller, Get, Param, Post, Query } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import {
  StorageMigrationBatchParamDto,
  StorageMigrationEstimateQueryDto,
  StorageMigrationEstimateResponseDto,
  StorageMigrationRollbackResponseDto,
  StorageMigrationStartDto,
  StorageMigrationStartResponseDto,
  StorageMigrationStatusResponseDto,
} from 'src/dtos/storage-migration.dto.js';
import { ApiTag, Permission } from 'src/enum.js';
import { Authenticated } from 'src/middleware/auth.guard.js';
import { StorageMigrationService } from 'src/services/storage-migration.service.js';

@ApiTags(ApiTag.StorageMigration)
@Controller('storage-migration')
export class StorageMigrationController {
  constructor(private service: StorageMigrationService) {}

  @Get('estimate')
  @Authenticated({ permission: Permission.JobRead, admin: true })
  @Endpoint({
    summary: 'Get storage migration estimate',
    description: 'Estimate the number of files and approximate size that would be migrated for the given direction.',
    history: new HistoryBuilder().added('v2.5.0').alpha('v2.5.0'),
  })
  getEstimate(
    @Query() { direction, includeExternalLibraries }: StorageMigrationEstimateQueryDto,
  ): Promise<StorageMigrationEstimateResponseDto> {
    return this.service.getEstimate(direction, includeExternalLibraries);
  }

  @Post('start')
  @Authenticated({ permission: Permission.JobCreate, admin: true })
  @Endpoint({
    summary: 'Start storage migration',
    description: 'Start a storage backend migration job to move files between disk and S3 storage.',
    history: new HistoryBuilder().added('v2.5.0').alpha('v2.5.0'),
  })
  start(@Body() dto: StorageMigrationStartDto): Promise<StorageMigrationStartResponseDto> {
    return this.service.start(dto);
  }

  @Get('status')
  @Authenticated({ permission: Permission.JobRead, admin: true })
  @Endpoint({
    summary: 'Get storage migration status',
    description: 'Retrieve the current status of the storage migration queue, including active and pending job counts.',
    history: new HistoryBuilder().added('v2.5.0').alpha('v2.5.0'),
  })
  getStatus(): Promise<StorageMigrationStatusResponseDto> {
    return this.service.getStatus();
  }

  @Post('rollback/:batchId')
  @Authenticated({ permission: Permission.JobCreate, admin: true })
  @Endpoint({
    summary: 'Rollback a storage migration batch',
    description: 'Rollback a previously completed storage migration batch by reverting all database path changes.',
    history: new HistoryBuilder().added('v2.5.0').alpha('v2.5.0'),
  })
  rollback(@Param() { batchId }: StorageMigrationBatchParamDto): Promise<StorageMigrationRollbackResponseDto> {
    return this.service.rollback(batchId);
  }
}
