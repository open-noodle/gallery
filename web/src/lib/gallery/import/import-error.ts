import { NoRoomError } from '#lib/gallery/import/blob-collector.ts';
import { getServerErrorMessage } from '#lib/utils/handle-error.ts';
import type { MessageFormatter } from 'svelte-i18n';

const isUploadError = (error: unknown): error is { statusCode: number; message: string; details: unknown } =>
  error instanceof Error && error.name === 'ApiError' && 'statusCode' in error;

/** Why an item failed, in words for the person importing. */
export function describeImportError($t: MessageFormatter, error: unknown): string {
  if (error instanceof NoRoomError) {
    return $t('import_error_no_room');
  }
  // A request that never got an answer rejects with the bare XHR event.
  if (error instanceof Event || (error instanceof TypeError && /fetch/i.test(error.message))) {
    return $t('import_error_network');
  }
  if (isUploadError(error)) {
    // Usually a reverse proxy's upload limit, answered with a page rather than a message.
    if (error.statusCode === 413) {
      return $t('import_error_too_large');
    }
    const message = (error.details as { message?: unknown } | null)?.message;
    return typeof message === 'string' ? message : error.message || $t('import_unknown_error');
  }
  return getServerErrorMessage(error) || (error instanceof Error && error.message) || $t('import_unknown_error');
}
