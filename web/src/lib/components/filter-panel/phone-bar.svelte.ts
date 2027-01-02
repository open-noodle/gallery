import { getContext, setContext } from 'svelte';

/** What the page offers the phone's floating bottom bar, beside Years / Months / All: the filter button on its left
(with its dot while a filter is on). A page that offers nothing gets no button. */
export type PhoneBarOffer = {
  filters?: { active: boolean; onOpen: () => void };
};

const KEY = Symbol('phone-bar');

export class PhoneBar {
  #offer: () => PhoneBarOffer;

  constructor(offer: () => PhoneBarOffer) {
    this.#offer = offer;
  }

  get filters() {
    return this.#offer().filters;
  }
}

export const setPhoneBar = (bar: PhoneBar) => setContext(KEY, bar);
export const getPhoneBar = () => getContext<PhoneBar | undefined>(KEY);
