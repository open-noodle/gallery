import { redirect } from '@sveltejs/kit';

type MergedPerson = { id: string; primaryProfile?: { id?: string } };

const storageKey = 'gallery-merged-people';

const read = (): Record<string, string> => {
  try {
    return JSON.parse(sessionStorage.getItem(storageKey) ?? '{}');
  } catch {
    return {};
  }
};

/**
Remembers, for this tab, who the merged people became. A merge can replace the address it was made on, but the tab's
history may hold more addresses of a person who is gone: the photo that was open on their page, and the page before it.
*/
export const rememberMerge = (sources: MergedPerson[], target: { id: string }) => {
  const merged = read();
  for (const source of sources) {
    merged[source.id] = target.id;
    if (source.primaryProfile?.id) {
      merged[source.primaryProfile.id] = target.id;
    }
  }
  // Somebody merged away earlier can be the survivor of a merge now.
  delete merged[target.id];
  sessionStorage.setItem(storageKey, JSON.stringify(merged));
};

const findSurvivor = (id: string) => {
  const merged = read();
  const seen = new Set<string>();
  let survivor = id;
  while (merged[survivor] !== undefined && !seen.has(survivor)) {
    seen.add(survivor);
    survivor = merged[survivor];
  }
  return survivor === id ? undefined : survivor;
};

/** Sends an address of a person who was merged away in this tab to the same address of the person they became. */
export const redirectToSurvivor = (id: string, url: URL) => {
  const survivor = findSurvivor(id);
  if (!survivor) {
    return;
  }
  const address = url.pathname.replace(`/people/${id}`, () => `/people/${survivor}`) + url.search;
  // Back and Forward keep the old address in the address bar when a load redirects, so the entry is changed here.
  if (location.pathname === url.pathname) {
    history.replaceState(history.state, '', address);
  }
  redirect(307, address);
};
