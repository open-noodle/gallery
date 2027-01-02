import { BadRequestException, ForbiddenException } from '@nestjs/common';

/** What a read gives, or 'denied' when it is refused. Any other error is thrown. */
export const attempt = async <T>(fn: () => Promise<T>): Promise<T | 'denied'> => {
  try {
    return await fn();
  } catch (error) {
    // A non-member is refused with 403 by the space service and with 400 by requireAccess (no read access).
    if (
      error instanceof ForbiddenException ||
      (error instanceof BadRequestException && error.message.startsWith('Not found or no'))
    ) {
      return 'denied';
    }
    throw error;
  }
};
