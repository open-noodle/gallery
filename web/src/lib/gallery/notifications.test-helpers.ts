import en from '#i18n/en.json';
import { addMessages } from 'svelte-i18n';

/** Unit tests run in the `dev` locale, which renders keys; give it the real English `notify_*` copy. */
export const useNotifyMessages = () =>
  beforeAll(() => {
    addMessages('dev', Object.fromEntries(Object.entries(en).filter(([key]) => key.startsWith('notify_'))));
  });
