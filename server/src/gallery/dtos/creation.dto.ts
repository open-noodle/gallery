import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';
import { CreationLook, CreationMake, CreationOften, CreationStatus, CreationWhen } from 'src/enum.js';
import { isoDatetimeToDate, nonEmptyPartial } from 'src/validation.js';

const WhenSchema = z
  .enum(CreationWhen)
  .describe(
    'What a rule waits for: a trip that ended, a person, any pet, a new favorite, photos that show some words, a burst, or a place photographed again',
  )
  .meta({ id: 'CreationWhen' });
const MakeSchema = z
  .enum(CreationMake)
  .describe(
    'What is made: a collage, a photo booth strip, one photo with a look, a then and now, a flipbook, or a film. A film is opened in the film maker, with these photos and videos',
  )
  .meta({ id: 'CreationMake' });
const LookSchema = z.enum(CreationLook).describe('Colors of the photos').meta({ id: 'CreationLook' });
const OftenSchema = z.enum(CreationOften).describe('At most once in this time').meta({ id: 'CreationOften' });

const recipe = {
  when: WhenSchema,
  personId: z
    .uuid()
    .nullable()
    .optional()
    .describe('Whom it is about, for `person`: a person or pet of your own library'),
  words: z.string().trim().max(100).nullable().optional().describe('What the photos show, for `words`'),
  make: MakeSchema,
  look: LookSchema,
};

const CreationRecipeSchema = z.object(recipe).meta({ id: 'CreationRecipeDto' });

const ownRule = {
  name: z.string().trim().min(1).max(60).describe('Name of the rule'),
  ...recipe,
  often: OftenSchema,
  isEnabled: z.boolean().optional().describe('Whether the rule is on'),
};

const CreationRuleCreateSchema = z.object(ownRule).meta({ id: 'CreationRuleCreateDto' });
const CreationRuleUpdateSchema = nonEmptyPartial({
  ...ownRule,
  isEnabled: z.boolean().describe('Whether the rule is on'),
}).meta({
  id: 'CreationRuleUpdateDto',
});

const CreationRuleResponseSchema = z
  .object({
    id: z.uuid().describe('Rule ID'),
    fixedKey: z
      .string()
      .nullable()
      .describe('Which of the rules everybody has, or null for one you wrote. Of a fixed rule only the switch changes'),
    name: z.string().describe('Name you gave it; empty for a fixed rule, which clients name by its key'),
    when: WhenSchema,
    personId: z.uuid().nullable().describe('Whom it is about'),
    words: z.string().nullable().describe('What the photos show'),
    make: MakeSchema,
    look: LookSchema,
    often: OftenSchema,
    isEnabled: z.boolean().describe('Whether the rule is on'),
  })
  .meta({ id: 'CreationRuleResponseDto' });

const CreationPhotoSchema = z
  .object({
    id: z.uuid().describe('Asset ID'),
    takenAt: isoDatetimeToDate.describe('When it was taken, in its own local time written as UTC'),
    thumbhash: z.string().nullable().describe('Thumbhash, base64 encoded'),
    width: z.int().nullable().describe('Width in pixels, as it is shown'),
    height: z.int().nullable().describe('Height in pixels, as it is shown'),
    duration: z.int().nullable().describe('Length of a video in milliseconds; null for a photo'),
  })
  .meta({ id: 'CreationPhotoDto' });

const found = {
  photos: z.array(CreationPhotoSchema).describe('The photos, in the order they are drawn'),
  place: z.string().nullable().describe('City or country, for a trip or a place'),
};

const CreationPreviewResponseSchema = z.object(found).meta({ id: 'CreationPreviewResponseDto' });

const CreationResponseSchema = z
  .object({
    id: z.uuid().describe('Creation ID'),
    rule: CreationRuleResponseSchema.nullable().describe('The rule behind it'),
    when: WhenSchema,
    make: MakeSchema,
    look: LookSchema,
    ...found,
    createdAt: isoDatetimeToDate.describe('When it was suggested'),
  })
  .meta({ id: 'CreationResponseDto' });

const CreationUpdateSchema = z
  .object({
    status: z
      .enum(CreationStatus)
      .extract(['Saved', 'Dismissed'])
      .describe('`saved` once its photo is uploaded or its film is asked for, `dismissed` when it is not wanted')
      .meta({ id: 'CreationAnswer' }),
    assetId: z.uuid().optional().describe('The uploaded photo, so that no later creation is made of it'),
  })
  .meta({ id: 'CreationUpdateDto' });

export class CreationRecipeDto extends createZodDto(CreationRecipeSchema) {}
export class CreationRuleCreateDto extends createZodDto(CreationRuleCreateSchema) {}
export class CreationRuleUpdateDto extends createZodDto(CreationRuleUpdateSchema) {}
export class CreationRuleResponseDto extends createZodDto(CreationRuleResponseSchema) {}
export class CreationPreviewResponseDto extends createZodDto(CreationPreviewResponseSchema) {}
export class CreationResponseDto extends createZodDto(CreationResponseSchema) {}
export class CreationUpdateDto extends createZodDto(CreationUpdateSchema) {}
