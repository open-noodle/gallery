import { Body, Controller, HttpCode, HttpStatus, Post } from '@nestjs/common';
import { ApiTags } from '@nestjs/swagger';
import { Endpoint, HistoryBuilder } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { ApiTag, Permission } from 'src/enum.js';
import {
  FaceReviewAnswersDto,
  FaceReviewAnswersResponseDto,
  FaceReviewQueryDto,
  FaceReviewResponseDto,
} from 'src/gallery/dtos/face-review.dto.js';
import { FaceReviewService } from 'src/gallery/services/face-review.service.js';
import { Auth, Authenticated } from 'src/middleware/auth.guard.js';

@ApiTags(ApiTag.People)
@Controller('face-review')
export class FaceReviewController {
  constructor(private service: FaceReviewService) {}

  // PersonUpdate, not PersonRead: the queue is the caller's own review work, as for GET /people/{id}/face-suggestions.
  @Post('questions')
  @Authenticated({ permission: Permission.PersonUpdate })
  @HttpCode(HttpStatus.OK)
  @Endpoint({
    summary: 'Get face review questions',
    description:
      "The caller's own unnamed people and ungrouped faces to identify, the answers that sort the most photos first.",
    history: new HistoryBuilder().added('v4.0.1').alpha('v4.0.1'),
  })
  getFaceReviewQuestions(@Auth() auth: AuthDto, @Body() dto: FaceReviewQueryDto): Promise<FaceReviewResponseDto> {
    return this.service.getQuestions(auth, dto);
  }

  @Post('answers')
  @Authenticated({ permission: Permission.PersonMerge })
  @HttpCode(HttpStatus.OK)
  @Endpoint({
    summary: 'Save face review answers',
    description:
      'Save answers in order. One that cannot be saved is reported in its result and does not stop the others.',
    history: new HistoryBuilder().added('v4.0.1').alpha('v4.0.1'),
  })
  saveFaceReviewAnswers(
    @Auth() auth: AuthDto,
    @Body() dto: FaceReviewAnswersDto,
  ): Promise<FaceReviewAnswersResponseDto> {
    return this.service.saveAnswers(auth, dto);
  }
}
