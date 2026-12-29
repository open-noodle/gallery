import { Controller, Get } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import { ApiTag, Permission } from 'src/enum.js';
import { FutoBackupsStatusResponseDto } from 'src/gallery/dtos/futo-backups.dto.js';
import { FutoBackupsRepository } from 'src/gallery/repositories/futo-backups.repository.js';
import { Authenticated } from 'src/middleware/auth.guard.js';

// Gallery no longer ships FUTO Backups. The web app tells the admins of a server that used it.
@ApiTags(ApiTag.Maintenance)
@Controller('admin/futo-backups')
export class FutoBackupsAdminController {
  constructor(private repository: FutoBackupsRepository) {}

  @Get('status')
  @Authenticated({ permission: Permission.SystemConfigRead, admin: true })
  @Endpoint({
    summary: 'Get FUTO Backups status',
    description: 'Returns whether FUTO Backups, which Gallery no longer includes, was used on this server.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  async getFutoBackupsStatus(): Promise<FutoBackupsStatusResponseDto> {
    return { wasUsed: await this.repository.hasBackup() };
  }
}
