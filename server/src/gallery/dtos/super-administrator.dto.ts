import { createZodDto } from '@immich/nestjs-standard-schema/zod';
import z from 'zod';

// Query of the super-administration activity list. Excluded from the generated clients with its controller.
const SuperAdministratorActivityQuerySchema = z.object({
  before: z.uuid().optional().describe('Return the entries recorded before this entry'),
  limit: z.coerce.number().int().min(1).max(200).optional().describe('Most entries to return (default 50)'),
});

export class SuperAdministratorActivityQueryDto extends createZodDto(SuperAdministratorActivityQuerySchema) {}
