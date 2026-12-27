import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';

// DTOs of the face review queue (specs/2026-12-26-face-review-queue-design.md).

const FaceReviewKindSchema = z
  .enum(['group', 'face'])
  .describe('A whole unnamed person, or one face that belongs to nobody')
  .meta({ id: 'FaceReviewKind' });

const FaceReviewAnswerTypeSchema = z
  .enum(['same', 'different', 'name', 'hide'])
  .describe(
    'same: it is the person in personId. different: it is not the person in personId. name: a new person called name. hide: hide the group, or stop suggesting the face',
  )
  .meta({ id: 'FaceReviewAnswerType' });

/** ServerFeaturesSchema */
export const FaceReviewServerFeatures = {
  faceReview: z
    .boolean()
    .optional()
    .describe('Whether the face review queue exists and face suggestions are enabled. Absent on older servers.'),
};

const MAX_SKIPPED = 10_000;

const FaceReviewQuerySchema = z
  .object({
    size: z.int().min(1).max(50).default(12).describe('Number of questions to return'),
    skipIds: z
      .array(z.uuidv4())
      .max(MAX_SKIPPED)
      .default([])
      .describe('Groups and faces to leave out: already on screen, skipped, or answered but not saved yet'),
  })
  .meta({ id: 'FaceReviewQueryDto' });

const FaceReviewFaceSchema = z
  .object({
    assetFaceId: z.uuidv4().describe('Asset face ID'),
    assetId: z.uuidv4().describe('Asset ID containing the face'),
    imageHeight: z.int().min(0).describe('Image height in pixels'),
    imageWidth: z.int().min(0).describe('Image width in pixels'),
    boundingBoxX1: z.int().describe('Bounding box X1 coordinate'),
    boundingBoxX2: z.int().describe('Bounding box X2 coordinate'),
    boundingBoxY1: z.int().describe('Bounding box Y1 coordinate'),
    boundingBoxY2: z.int().describe('Bounding box Y2 coordinate'),
    fileCreatedAt: z.string().meta({ format: 'date-time' }).optional().describe('Asset creation date'),
    videoFrameTime: z
      .number()
      .meta({ format: 'double' })
      .min(0)
      .nullable()
      .optional()
      .describe('As in PersonFaceSuggestionResponseDto'),
  })
  .meta({ id: 'FaceReviewFaceDto' });

const FaceReviewPersonSchema = z
  .object({
    id: z.uuidv4().describe('Person ID'),
    name: z.string().describe('Person name'),
    updatedAt: z.string().meta({ format: 'date-time' }).describe('Last update date, to refresh the thumbnail'),
  })
  .meta({ id: 'FaceReviewPersonDto' });

const FaceReviewQuestionSchema = z
  .object({
    id: z.uuidv4().describe('Person ID of the group, or asset face ID'),
    kind: FaceReviewKindSchema,
    photoCount: z.int().min(0).describe('Photos the answer covers'),
    hasMatch: z.boolean().describe('Whether the first of the people is close enough to suggest'),
    people: z
      .array(FaceReviewPersonSchema)
      .describe('The most similar named people, most similar first, at most three'),
    faces: z.array(FaceReviewFaceSchema).describe('A few faces of the group, or the one face'),
  })
  .meta({ id: 'FaceReviewQuestionDto' });

const FaceReviewResponseSchema = z
  .object({
    enabled: z.boolean().describe('False when face suggestions are switched off; there are no questions then'),
    total: z.int().min(0).describe('Questions left, without the skipped ones'),
    questions: z.array(FaceReviewQuestionSchema),
  })
  .meta({ id: 'FaceReviewResponseDto' });

const FaceReviewAnswerSchema = z
  .object({
    id: z.uuidv4().describe('Person ID of the group, or asset face ID'),
    kind: FaceReviewKindSchema,
    answer: FaceReviewAnswerTypeSchema,
    personId: z.uuidv4().optional().describe('The person, for same and different'),
    name: z.string().trim().min(1).optional().describe('The new name, for name'),
    confirmCrossOwner: z.boolean().optional().describe('As in MergePersonDto'),
  })
  .superRefine((value, ctx) => {
    if ((value.answer === 'same' || value.answer === 'different') && !value.personId) {
      ctx.addIssue({ code: z.ZodIssueCode.custom, path: ['personId'], message: 'personId is required' });
    }
    if (value.answer === 'name' && !value.name) {
      ctx.addIssue({ code: z.ZodIssueCode.custom, path: ['name'], message: 'name is required' });
    }
  })
  .meta({ id: 'FaceReviewAnswerDto' });

const FaceReviewAnswersSchema = z
  .object({
    answers: z
      .array(FaceReviewAnswerSchema)
      .min(1)
      .max(20)
      .describe('Answers, saved one after the other in this order'),
  })
  .meta({ id: 'FaceReviewAnswersDto' });

const FaceReviewAnswerResultSchema = z
  .object({
    id: z.uuidv4().describe('The id of the answer'),
    acted: z.boolean().describe('Whether the answer changed anything. False when it was already settled elsewhere'),
    personId: z.uuidv4().optional().describe('The person the group or face now belongs to'),
    error: z
      .string()
      .optional()
      .describe('Why the answer was not saved: a merge error code, not_found or failed. Absent when it was'),
  })
  .meta({ id: 'FaceReviewAnswerResultDto' });

const FaceReviewAnswersResponseSchema = z
  .object({ results: z.array(FaceReviewAnswerResultSchema).describe('One result per answer, in the same order') })
  .meta({ id: 'FaceReviewAnswersResponseDto' });

export type FaceReviewAnswer = z.infer<typeof FaceReviewAnswerSchema>;
export type FaceReviewAnswerResult = z.infer<typeof FaceReviewAnswerResultSchema>;

export class FaceReviewQueryDto extends createZodDto(FaceReviewQuerySchema) {}
export class FaceReviewResponseDto extends createZodDto(FaceReviewResponseSchema) {}
export class FaceReviewAnswersDto extends createZodDto(FaceReviewAnswersSchema) {}
export class FaceReviewAnswersResponseDto extends createZodDto(FaceReviewAnswersResponseSchema) {}
