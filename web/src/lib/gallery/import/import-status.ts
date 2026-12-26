import { formatTimeLeft } from '#lib/gallery/import/transfer-rate.ts';
import type { takeoutImportManager } from '#lib/gallery/managers/takeout-import-manager.svelte.ts';
import type { MessageFormatter, Translations } from 'svelte-i18n';

type Manager = typeof takeoutImportManager;

export const getImportTitle = ({ phase, hasProblems }: Manager): Translations => {
  if (phase === 'stopped') {
    return 'import_stopped_title';
  }
  if (phase === 'done') {
    return hasProblems ? 'import_finished_problems' : 'import_complete';
  }
  return 'import_importing';
};

/** What is happening right now, in one line. */
export const getImportActivity = ($t: MessageFormatter, manager: Manager, locale?: string): string => {
  if (manager.phase === 'albums') {
    return $t('import_creating_albums');
  }
  if (manager.isStopping) {
    return $t('import_stopping');
  }
  if (manager.isPaused) {
    return $t('import_paused');
  }
  return manager.secondsLeft === undefined
    ? $t('import_estimating')
    : $t('import_eta', { values: { time: formatTimeLeft(manager.secondsLeft, locale) } });
};
