import { Controller, Get } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, Permission } from 'src/enum.js';
import { TagOverviewResponseDto } from 'src/gallery/dtos/tag.dto.js';
import { TagOverviewService } from 'src/gallery/services/tag-overview.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';

@ApiTags(ApiTag.Tags)
@Controller('tags')
export class TagOverviewController {
  constructor(private service: TagOverviewService) {}

  // Mounted before TagController (src/gallery/index.ts), whose GET /tags/:id would take this path.
  @Get('overview')
  @Authenticated({ permission: Permission.TagRead })
  @Endpoint({
    summary: 'Retrieve tags with counts and covers',
    description:
      'Every tag the caller sees, once per path, with how many photos and videos it has and its newest one. A parent tag includes the tags below it.',
    history: new HistoryBuilder().added('v1').internal('v1'),
  })
  getTagOverview(@Auth() auth: AuthDto): Promise<TagOverviewResponseDto[]> {
    return this.service.getOverview(auth);
  }
}
