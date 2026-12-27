import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';
import { UserResponseSchema } from 'src/dtos/user.dto.js';

// Several logins in one library (specs/2026-12-27-library-logins-design.md).

const LibraryPeopleResponseSchema = z
  .object({
    ownerId: z.uuidv4().describe('The account that owns the library the caller works in'),
    loginId: z.uuidv4().describe('The account the caller signed in with'),
    people: z
      .array(UserResponseSchema)
      .describe('Everyone who works in the library, its owner first. Empty when only the owner does'),
  })
  .meta({ id: 'LibraryPeopleResponseDto' });

export class LibraryPeopleResponseDto extends createZodDto(LibraryPeopleResponseSchema) {}

const LibraryLoginResponseSchema = z
  .object({
    userId: z.uuidv4().describe('The account that signs in'),
    ownerId: z.uuidv4().describe('The account whose library it works in'),
    createdAt: z.string().meta({ format: 'date-time' }).describe('Since when'),
  })
  .meta({ id: 'LibraryLoginResponseDto' });

export class LibraryLoginResponseDto extends createZodDto(LibraryLoginResponseSchema) {}

export class LibraryLoginCreateDto extends createZodDto(
  z
    .object({
      userId: z.uuidv4().describe('The account that will work in the library. It must have no photos of its own'),
      ownerId: z.uuidv4().describe('The account that owns the library'),
    })
    .meta({ id: 'LibraryLoginCreateDto' }),
) {}
