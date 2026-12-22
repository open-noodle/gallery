import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { getBaseUrl } from '@immich/sdk';

/**
How far an import got, so the page can say so after the tab was closed. The browser does not let a
page reopen the files, and only these counts are kept: no names, dates or places.
*/
export interface UnfinishedImport {
  done: number;
  total: number;
}

const storageKey = () => `gallery:takeout-import:${JSON.stringify([getBaseUrl(), authManager.user.id])}`;

export function loadUnfinishedImport(): UnfinishedImport | undefined {
  try {
    const { done, total } = JSON.parse(localStorage.getItem(storageKey()) ?? '{}') as Partial<UnfinishedImport>;
    return typeof done === 'number' && typeof total === 'number' ? { done, total } : undefined;
  } catch {
    return undefined;
  }
}

export function saveUnfinishedImport(progress: UnfinishedImport | undefined): void {
  try {
    if (progress) {
      localStorage.setItem(storageKey(), JSON.stringify(progress));
    } else {
      localStorage.removeItem(storageKey());
    }
  } catch {
    // Importing still works when storage is unavailable.
  }
}
