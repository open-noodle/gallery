import { PersistedLocalStorage } from '#lib/utils/persisted.ts';
import { mostColumns, resolveColumns, type OverviewGrouping } from './overview-layout';

type ChosenColumns = Partial<Record<OverviewGrouping, number>>;

const isChosenColumns = (value: unknown): value is ChosenColumns =>
  typeof value === 'object' &&
  value !== null &&
  Object.values(value).every((columns) => Number.isSafeInteger(columns) && columns > 0);

/** How many cards share a row, chosen per browser and separately for Years and Months. */
class OverviewSize {
  readonly #stored = new PersistedLocalStorage<ChosenColumns>(
    'gallery-overview-columns',
    {},
    { valid: isChosenColumns },
  );
  // The layout is derived from this, also where nothing on screen reads it yet, which the storage does not track.
  #chosen = $state.raw(this.#stored.current);
  /** The width of the overview on screen, which the size control's range follows. */
  width = $state(0);
  readonly most = $derived(mostColumns(this.width));

  columns(grouping: OverviewGrouping, width = this.width) {
    return resolveColumns(grouping, width, this.#chosen[grouping]);
  }

  set(grouping: OverviewGrouping, columns: number) {
    const next = Math.min(this.most, Math.max(1, columns));
    if (next !== this.columns(grouping)) {
      this.#chosen = { ...this.#chosen, [grouping]: next };
      this.#stored.current = this.#chosen;
    }
  }

  reset() {
    this.#chosen = {};
    this.#stored.current = {};
  }
}

export const overviewSize = new OverviewSize();
