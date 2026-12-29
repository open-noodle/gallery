import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';

const FutoBackupsStatusResponseSchema = z
  .object({
    wasUsed: z.boolean().describe('Whether a FUTO Backups backup was set up on this server by an earlier release'),
  })
  .meta({ id: 'FutoBackupsStatusResponseDto' });

export class FutoBackupsStatusResponseDto extends createZodDto(FutoBackupsStatusResponseSchema) {}
