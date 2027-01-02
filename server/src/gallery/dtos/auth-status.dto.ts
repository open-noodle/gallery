import z from 'zod';

// Fork fields on AuthStatusResponseDto (one spread in src/dtos/auth.dto.ts). A leaf module, so auth.dto.ts can import it.
export const GalleryAuthStatusExtension = {
  privateUnlocked: z
    .boolean()
    .optional()
    .describe('Whether this session shows private photos (private mode). Absent or false means locked'),
  privateUnlockedUntil: z
    .string()
    .optional()
    .describe(
      'When this session hides private photos again (ISO 8601); absent while locked or when unlocked until locked',
    ),
};
