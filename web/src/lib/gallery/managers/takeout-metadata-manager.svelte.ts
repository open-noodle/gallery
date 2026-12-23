/** The pending-metadata journal belongs to Gallery, so its manager stays in the fork namespace. */
class TakeoutMetadataManager {
  // Only ids are persisted, never descriptions or coordinates. The fallback survives storage
  // failures in the current page; localStorage also survives reopening the importer.
  #pending = new Map<string, string>();

  getPending(key: string): string | undefined {
    try {
      return this.#pending.get(key) ?? localStorage.getItem(key) ?? undefined;
    } catch {
      return this.#pending.get(key);
    }
  }

  hasPending(key: string): boolean {
    return this.getPending(key) !== undefined;
  }

  /** `true` only marks the work; a string is kept with it. */
  setPending(key: string, value: boolean | string): void {
    const stored = value === true ? 'pending' : value;
    if (stored) {
      this.#pending.set(key, stored);
    } else {
      this.#pending.delete(key);
    }
    try {
      if (stored) {
        localStorage.setItem(key, stored);
      } else {
        localStorage.removeItem(key);
      }
    } catch {
      // Uploading still works when storage is unavailable.
    }
  }
}

export const takeoutMetadataManager = new TakeoutMetadataManager();
