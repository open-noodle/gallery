import type ScopedSearch from '#lib/components/search/scoped-search.svelte';
import { getContext, setContext, type ComponentProps } from 'svelte';

/**
What the page offers the phone's floating bottom bar, beside Years / Months / All: the filter button on its left
(with its dot while a filter is on), the magnifier on its right. A page that offers nothing gets neither button.
*/
export type PhoneBarOffer = {
  filters?: { active: boolean; onOpen: () => void };
  search?: ComponentProps<typeof ScopedSearch>;
};

const KEY = Symbol('phone-bar');

export class PhoneBar {
  #offer: () => PhoneBarOffer;
  /** The search field is open: it takes the place of the bar. */
  searchOpen = $state(false);
  /** Set by the field when it is mounted; called from the magnifier's own touch. */
  openSearch?: () => void;

  constructor(offer: () => PhoneBarOffer) {
    this.#offer = offer;
  }

  get filters() {
    return this.#offer().filters;
  }

  get search() {
    return this.#offer().search;
  }
}

export const setPhoneBar = (bar: PhoneBar) => setContext(KEY, bar);
export const getPhoneBar = () => getContext<PhoneBar | undefined>(KEY);
