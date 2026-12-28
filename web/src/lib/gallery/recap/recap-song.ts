/** A music file of the user's. It stays in this browser. */
export type OwnSong = { name: string; file: Blob };

const STORE = 'song';
const KEY = 'own';

const settled = <T>(request: IDBRequest<T>) =>
  new Promise<T>((resolve, reject) => {
    request.addEventListener('success', () => resolve(request.result));
    request.addEventListener('error', () => reject(request.error ?? new Error('IndexedDB failed')));
  });

// Too large for localStorage. The Cache API would need HTTPS, which many home servers do not have.
const withStore = async <T>(mode: IDBTransactionMode, use: (store: IDBObjectStore) => IDBRequest<T>) => {
  const opening = indexedDB.open('gallery-recap', 1);
  opening.addEventListener('upgradeneeded', () => opening.result.createObjectStore(STORE));
  const database = await settled(opening);
  try {
    return await settled(use(database.transaction(STORE, mode).objectStore(STORE)));
  } finally {
    database.close();
  }
};

export const loadSong = () => withStore<OwnSong | undefined>('readonly', (store) => store.get(KEY));
export const saveSong = (song: OwnSong) => withStore('readwrite', (store) => store.put(song, KEY));
