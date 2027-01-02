import { Controller, Get } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import { ApiTag } from 'src/enum.js';
import { ScatteredPeopleResponseDto } from 'src/gallery/dtos/scattered-people.dto.js';
import { GalleryPeopleService } from 'src/gallery/services/gallery-people.service.js';
import { Authenticated } from 'src/middleware/auth.guard.js';

// Read-only, and admin-only like the rest of the Face Cleanup console: it lists people of every user
// (specs/2026-12-22-scattered-people-design.md).
@ApiTags(ApiTag.Faces)
@Controller('admin/scattered-people')
export class ScatteredPeopleAdminController {
  constructor(private service: GalleryPeopleService) {}

  @Get()
  @Authenticated({ admin: true })
  @Endpoint({
    summary: 'List scattered people',
    description:
      'Lists the people of all users whose faces resemble each other so little that they are probably a mix of different faces, most scattered first.',
    history: new HistoryBuilder().added('v1').beta('v1'),
  })
  getScatteredPeople(): Promise<ScatteredPeopleResponseDto> {
    return this.service.getScatteredPeople();
  }
}
