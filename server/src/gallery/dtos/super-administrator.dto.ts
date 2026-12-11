import { createZodDto } from 'nestjs-zod';
import z from 'zod';

export class SuperAdministratorAssetQueryDto extends createZodDto(
  z.object({
    search: z.string().trim().max(160).default(''),
    page: z.coerce.number().int().min(0).max(10_000).default(0),
  }),
) {}

export class SuperAdministratorDateDto extends createZodDto(
  z.strictObject({ dateTimeOriginal: z.iso.datetime({ offset: true }) }),
) {}
