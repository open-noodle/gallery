import z from 'zod';

/** UserUpdateMeSchema: upstream dropped `password` in v4; Gallery apps up to v5.6.0 change their password through it. */
export const GalleryUserUpdateMeExtension = {
  password: z
    .string()
    .optional()
    .describe('User password (deprecated, use change password endpoint)')
    .meta({ deprecated: true }),
};
