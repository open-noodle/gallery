import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { updateCachedPerson } from '#lib/queries/person.query.ts';

// Gallery edits people through its own routes (Space people, identity endpoints), so upstream's cached people would
// otherwise keep the old name or cover. A Space person has no cached row and is left alone.
// eslint-disable-next-line unicorn/no-top-level-side-effects
eventManager.on({ PersonUpdate: (person) => updateCachedPerson(person.id, () => person) });
