import { describeImportError } from '#lib/gallery/import/import-error.ts';
import { groupByAlbum, summarizeAlbums, type AlbumSummary } from '#lib/gallery/import/takeout-albums.ts';
import { checksumLookalikes } from '#lib/gallery/import/takeout-lookalikes.ts';
import type { ImportOptions } from '#lib/gallery/import/takeout-metadata.ts';
import type { TakeoutSelection, TakeoutSourceInput } from '#lib/gallery/import/takeout-sources.ts';
import { indexTakeoutTgz, releaseTakeoutTgz } from '#lib/gallery/import/takeout-tgz.ts';
import { TransferRate } from '#lib/gallery/import/transfer-rate.ts';
import {
  loadUnfinishedImport,
  saveUnfinishedImport,
  type UnfinishedImport,
} from '#lib/gallery/import/unfinished-import.ts';
import { addToTakeoutAlbum, createTakeoutAlbum, getOwnAlbumsByName } from '#lib/gallery/queries/album.query.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import type { TakeoutMediaItem } from '#lib/utils/google-takeout-parser.ts';
import {
  combineTakeoutSources,
  indexTakeoutFiles,
  indexTakeoutZip,
  releaseTakeoutZips,
  type ScanResult,
  type TakeoutSourceIndex,
} from '#lib/utils/google-takeout-scanner.ts';
import { uploadTakeoutItem } from '#lib/utils/google-takeout-uploader.ts';
import type { AlbumResponseDto } from '@immich/sdk';
import { t } from 'svelte-i18n';
import { SvelteMap, SvelteSet } from 'svelte/reactivity';
import { get } from 'svelte/store';

export type ImportStage = 'files' | 'review' | 'import';

/** `stopped` keeps its place: the import can be continued until it is reset or the tab closes. */
export type ImportPhase = 'idle' | 'uploading' | 'albums' | 'stopped' | 'done';

export interface TakeoutSource {
  id: number;
  kind: TakeoutSourceInput['kind'];
  name: string;
  size: number;
  status: 'waiting' | 'scanning' | 'ready' | 'error';
  /** 0 to 1 */
  progress: number;
  mediaCount: number;
}

/** Unfinished counts are written this often, not after every photo. */
const SAVE_EVERY = 10;

/** Albums are filled this often during an import, so that one cut short has filled them up to here. */
export const FILL_ALBUMS_EVERY = 500;

const defaultOptions = (): ImportOptions => ({
  importFavorites: true,
  importArchived: true,
  importDescriptions: true,
});

/**
A Google Photos import, from picking files to the finished albums. It belongs to the app rather than
to the import page, so the upload carries on while the user looks at something else.
*/
class TakeoutImportManager {
  stage = $state<ImportStage>('files');
  sources = $state<TakeoutSource[]>([]);
  unsupported = $state<string[]>([]);
  unfinished = $state<UnfinishedImport>();

  // Raw: a Takeout can hold a hundred thousand items, and their identity is used as a key.
  result = $state.raw<ScanResult>();
  albums = $state.raw<AlbumSummary[]>([]);
  selectedAlbums = new SvelteSet<string>();
  /** Albums the user already has under a name from the Takeout. The import adds to these. */
  existingAlbums = $state.raw<Map<string, AlbumResponseDto>>(new Map());
  existingAlbumsStatus = $state<'loading' | 'ready' | 'failed'>('loading');
  options = $state<ImportOptions>(defaultOptions());

  phase = $state<ImportPhase>('idle');
  isPaused = $state(false);
  isStopping = $state(false);
  imported = $state(0);
  duplicates = $state(0);
  /** Already on the server, but in the trash. */
  trashed = $state(0);
  failures = new SvelteMap<TakeoutMediaItem, string>();
  currentItem = $state.raw<TakeoutMediaItem>();
  currentAlbum = $state('');
  albumsDone = $state(0);
  /** After a stop: the selected albums hold every photo imported so far. */
  albumsUpToDate = $state(false);
  albumFailures = new SvelteMap<string, string>();
  bytesPerSecond = $state<number>();

  isScanning = $derived(this.sources.some(({ status }) => status === 'waiting' || status === 'scanning'));
  totalSize = $derived(this.result?.items.reduce((sum, { size }) => sum + size, 0) ?? 0);
  total = $derived(this.result?.items.length ?? 0);
  processed = $derived(this.imported + this.duplicates + this.trashed + this.failures.size);
  /** Work is under way, so closing the tab would cut it short. */
  isRunning = $derived(this.phase === 'uploading' || this.phase === 'albums');
  hasProblems = $derived(this.failures.size > 0 || this.albumFailures.size > 0);
  canReview = $derived(!this.isScanning && this.total > 0);
  /** Not before the user can see which albums are shared: adding photos shows them to other people. */
  canStart = $derived(this.existingAlbumsStatus === 'ready' || this.selectedAlbums.size === 0);

  #remainingBytes = $state(0);
  #currentBytes = $state(0);
  secondsLeft = $derived(
    this.phase === 'uploading' && this.bytesPerSecond
      ? Math.max(0, this.#remainingBytes - this.#currentBytes) / this.bytesPerSecond
      : undefined,
  );

  #nextId = 1;
  #inputs = new Map<number, TakeoutSourceInput>();
  #indexes = new Map<number, TakeoutSourceIndex>();
  #scan?: { id: number; controller: AbortController };
  #albumRequest?: symbol;

  #queue: TakeoutMediaItem[] = [];
  #assetIds = new Map<TakeoutMediaItem, string>();
  /** The photos this import gave each album, and which album that was: it may be deleted or replaced meanwhile. */
  #filled = new Map<string, { albumId: string; assetIds: Set<string> }>();
  /** Uploaded by this import, but failed afterwards. A retry finds them on the server as duplicates. */
  #uploadedBefore = new Set<TakeoutMediaItem>();
  #rate = new TransferRate();
  #resume?: () => void;
  /** Identifies the current run. A run that is no longer current stops touching the state. */
  #run?: symbol;

  constructor() {
    // The files belong to whoever picked them and must not carry on into the next user's library.
    eventManager.on({ AuthLogout: () => this.reset() });
  }

  /** Look up what an earlier visit left behind, unless there is already something on the page. */
  open() {
    if (this.sources.length === 0 && this.phase === 'idle') {
      this.unfinished = loadUnfinishedImport();
    }
  }

  dismissUnfinished() {
    this.unfinished = undefined;
    saveUnfinishedImport(undefined);
  }

  // ── Files ────────────────────────────────────────────────────────────────

  addSources({ sources, unsupported }: TakeoutSelection) {
    if (this.stage !== 'files') {
      return;
    }
    this.unsupported = unsupported;
    for (const input of sources) {
      const size = 'file' in input ? input.file.size : 0;
      if ('file' in input && this.sources.some((source) => source.name === input.name && source.size === size)) {
        continue;
      }
      const id = this.#nextId++;
      this.#inputs.set(id, input);
      this.sources.push({
        id,
        kind: input.kind,
        name: input.name,
        size,
        status: 'waiting',
        progress: 0,
        mediaCount: 0,
      });
    }
    void this.#scanNext();
  }

  removeSource(id: number) {
    if (this.#scan?.id === id) {
      this.#scan.controller.abort();
      this.#scan = undefined;
    }
    this.sources = this.sources.filter((source) => source.id !== id);
    this.#inputs.delete(id);
    this.#indexes.delete(id);
    if (!this.isScanning) {
      this.#combine();
    }
    void this.#scanNext();
  }

  async #scanNext() {
    const source = this.sources.find(({ status }) => status === 'waiting');
    if (this.#scan || !source) {
      return;
    }

    const input = this.#inputs.get(source.id)!;
    const scan = { id: source.id, controller: new AbortController() };
    const { signal } = scan.controller;
    this.#scan = scan;
    source.status = 'scanning';

    const onProgress = ({ done, total, mediaCount }: { done: number; total: number; mediaCount: number }) => {
      source.progress = done / total;
      source.mediaCount = mediaCount;
    };

    try {
      let index: TakeoutSourceIndex;
      if ('file' in input) {
        const read = input.kind === 'tgz' ? indexTakeoutTgz : indexTakeoutZip;
        index = await read(input.file, { onProgress, signal });
      } else {
        const files = await input.load();
        source.size = files.reduce((sum, { file }) => sum + file.size, 0);
        index = await indexTakeoutFiles(files, { onProgress, signal });
      }
      await checksumLookalikes(index, [...this.#indexes.values()], signal);
      if (this.#scan !== scan) {
        return;
      }
      this.#indexes.set(source.id, index);
      source.status = 'ready';
    } catch (error) {
      if (this.#scan !== scan) {
        return;
      }
      console.error(`Failed to read "${source.name}":`, error);
      source.status = 'error';
    }

    this.#scan = undefined;
    if (this.isScanning) {
      void this.#scanNext();
    } else {
      this.#combine();
    }
  }

  /** Match and total everything that was read, keeping the album choices already made. */
  #combine() {
    const indexes = this.sources.map(({ id }) => this.#indexes.get(id)).filter((index) => index !== undefined);
    const known = new Set(this.albums.map(({ name }) => name));
    this.result = combineTakeoutSources(indexes);
    this.albums = summarizeAlbums(this.result);

    const names = new Set(this.albums.map(({ name }) => name));
    for (const name of this.selectedAlbums) {
      if (!names.has(name)) {
        this.selectedAlbums.delete(name);
      }
    }
    for (const { name, isYearFolder } of this.albums) {
      if (!known.has(name) && !isYearFolder) {
        this.selectedAlbums.add(name);
      }
    }
  }

  // ── Review ───────────────────────────────────────────────────────────────

  async review() {
    if (!this.canReview) {
      return;
    }
    this.stage = 'review';
    await this.loadExistingAlbums();
  }

  async loadExistingAlbums() {
    const request = Symbol('existing-albums');
    this.#albumRequest = request;
    this.existingAlbumsStatus = 'loading';
    try {
      const albums = await getOwnAlbumsByName();
      if (this.#albumRequest === request) {
        this.existingAlbums = albums;
        this.existingAlbumsStatus = 'ready';
      }
    } catch (error) {
      if (this.#albumRequest === request) {
        console.error('Failed to load albums', error);
        this.existingAlbumsStatus = 'failed';
      }
    }
  }

  backToFiles() {
    if (this.stage === 'review') {
      this.stage = 'files';
    }
  }

  setAlbumsSelected(names: string[], selected: boolean) {
    for (const name of names) {
      if (selected) {
        this.selectedAlbums.add(name);
      } else {
        this.selectedAlbums.delete(name);
      }
    }
  }

  // ── Import ───────────────────────────────────────────────────────────────

  start() {
    if (this.stage !== 'review' || !this.result || !this.canStart) {
      return;
    }
    this.stage = 'import';
    this.unfinished = undefined;
    this.#queue = [...this.result.items];
    void this.#execute();
  }

  /** Carry on after `stop()`. */
  continue() {
    if (this.phase === 'stopped') {
      void this.#execute();
    }
  }

  /** Try every failed photo and album again. */
  retry() {
    if (this.phase === 'done' && this.hasProblems) {
      this.#queue = [...this.failures.keys()];
      this.failures.clear();
      void this.#execute();
    }
  }

  pause() {
    this.isPaused = this.phase === 'uploading';
  }

  resume() {
    this.isPaused = false;
    this.#resume?.();
  }

  /** Stop once the photo being uploaded is through. */
  stop() {
    if (this.phase === 'uploading') {
      this.isStopping = true;
      this.resume();
    }
  }

  async #execute() {
    const run = Symbol('takeout-import');
    this.#run = run;
    this.phase = 'uploading';
    this.isStopping = false;
    this.isPaused = false;
    this.#remainingBytes = this.#queue.reduce((sum, { size }) => sum + size, 0);
    let sinceFilled = 0;
    this.#save();

    while (this.#queue.length > 0) {
      if (this.isPaused) {
        await new Promise<void>((resolve) => (this.#resume = resolve));
      }
      if (this.#run !== run) {
        return;
      }
      if (this.isStopping) {
        break;
      }

      const item = this.#queue[0];
      this.currentItem = item;
      const startedAt = performance.now();
      const result = await uploadTakeoutItem(item, this.options, (loaded) => {
        if (this.#run === run) {
          this.#currentBytes = loaded;
        }
      });
      if (this.#run !== run) {
        return;
      }

      this.#queue.shift();
      this.#rate.add(item.size, performance.now() - startedAt);
      this.bytesPerSecond = this.#rate.bytesPerSecond;
      this.#remainingBytes -= item.size;
      this.#currentBytes = 0;

      if (result.status === 'error') {
        if (result.assetId) {
          this.#uploadedBefore.add(item);
        }
        this.failures.set(item, describeImportError(get(t), result.error));
      } else {
        this.#assetIds.set(item, result.assetId);
        if (result.status === 'imported' || this.#uploadedBefore.has(item)) {
          this.imported++;
        } else if (result.isTrashed) {
          this.trashed++;
        } else {
          this.duplicates++;
        }
      }
      if (this.processed % SAVE_EVERY === 0) {
        this.#save();
      }
      if (++sinceFilled < FILL_ALBUMS_EVERY || this.#queue.length === 0 || this.isStopping) {
        continue;
      }

      sinceFilled = 0;
      await this.#fillAlbumsSoFar(run);
      if (this.#run !== run) {
        return;
      }
    }

    this.currentItem = undefined;
    this.isPaused = false;
    if (this.#queue.length > 0) {
      this.#save();
      this.phase = 'albums';
      const isUpToDate = await this.#fillAlbumsSoFar(run);
      if (this.#run !== run) {
        return;
      }
      this.albumsUpToDate = isUpToDate;
      this.isStopping = false;
      this.phase = 'stopped';
      return;
    }

    this.phase = 'albums';
    await this.#fillAlbums(run);
    if (this.#run !== run) {
      return;
    }
    this.isStopping = false;
    this.currentAlbum = '';
    this.phase = 'done';
    saveUnfinishedImport(undefined);
  }

  /**
  Fill the albums with what has been imported so far. A failure is not reported: those photos are sent again the next
  time, and in the end by `#fillAlbums`, which does report. Resolves whether the selected albums hold everything so far.
  */
  async #fillAlbumsSoFar(run: symbol): Promise<boolean> {
    const photos = groupByAlbum(this.#assetIds, this.selectedAlbums);
    if (photos.size === 0) {
      return false;
    }

    let isUpToDate = true;
    try {
      const existing = await getOwnAlbumsByName();
      for (const [name, ids] of photos) {
        if (this.#run !== run) {
          return false;
        }
        try {
          const refused = await this.#fillAlbum(run, name, ids, existing.get(name));
          isUpToDate &&= refused === 0;
        } catch (error) {
          console.warn(`Could not fill the album "${name}" yet:`, error);
          isUpToDate = false;
        }
      }
    } catch (error) {
      // Creating them blind could leave a second copy of every album.
      console.warn('Could not load the albums, so none is filled yet:', error);
      return false;
    }
    return isUpToDate;
  }

  /** Safe to repeat: an album that exists is added to, and photos already in it stay as they are. */
  async #fillAlbums(run: symbol) {
    const photos = groupByAlbum(this.#assetIds, this.selectedAlbums);
    this.albumsDone = 0;
    this.albumFailures.clear();
    if (photos.size === 0) {
      return;
    }

    const translate = get(t);
    let existing: Map<string, AlbumResponseDto>;
    try {
      existing = await getOwnAlbumsByName();
    } catch (error) {
      if (this.#run !== run) {
        return;
      }
      // Creating them blind could leave a second copy of every album.
      for (const name of photos.keys()) {
        this.albumFailures.set(name, describeImportError(translate, error));
      }
      return;
    }

    for (const [name, ids] of photos) {
      if (this.#run !== run) {
        return;
      }
      this.currentAlbum = name;
      try {
        const refused = await this.#fillAlbum(run, name, ids, existing.get(name));
        if (this.#run !== run) {
          return;
        }
        if (refused > 0) {
          this.albumFailures.set(name, translate('import_album_partial', { values: { count: refused } }));
        } else {
          this.albumsDone++;
        }
      } catch (error) {
        if (this.#run !== run) {
          return;
        }
        this.albumFailures.set(name, describeImportError(translate, error));
      }
    }
  }

  /**
  Give an album the photos it was not given yet. One that is not the album filled earlier gets them all. Resolves how
  many photos the server refused. All of them are sent again then, since it is not known which.
  */
  async #fillAlbum(run: symbol, name: string, ids: Set<string>, album?: AlbumResponseDto): Promise<number> {
    const filled = this.#filled.get(name);
    const given = album && filled?.albumId === album.id ? filled.assetIds : new Set<string>();
    // eslint-disable-next-line unicorn/prefer-set-methods -- Chrome 109 has no Set.difference()
    const missing = [...ids].filter((id) => !given.has(id));
    if (missing.length === 0) {
      return 0;
    }

    const refused = album ? await addToTakeoutAlbum(album.id, missing) : 0;
    const { id: albumId } = album ?? (await createTakeoutAlbum(name, missing));
    if (refused === 0 && this.#run === run) {
      this.#filled.set(name, { albumId, assetIds: new Set(ids) });
    }
    return refused;
  }

  #save() {
    saveUnfinishedImport({ done: this.processed - this.failures.size, total: this.total });
  }

  /** Back to an empty first page. Whatever is running lets go after its current request. */
  reset() {
    this.#run = undefined;
    this.#resume?.();
    this.#scan?.controller.abort();
    this.#scan = undefined;
    this.#inputs.clear();
    this.#indexes.clear();
    this.#queue = [];
    this.#assetIds.clear();
    this.#filled.clear();
    this.#uploadedBefore.clear();
    this.#rate = new TransferRate();
    this.#remainingBytes = 0;
    this.#currentBytes = 0;
    releaseTakeoutZips();
    releaseTakeoutTgz();

    this.stage = 'files';
    this.sources = [];
    this.unsupported = [];
    this.unfinished = undefined;
    this.result = undefined;
    this.albums = [];
    this.selectedAlbums.clear();
    this.#albumRequest = undefined;
    this.existingAlbums = new Map();
    this.existingAlbumsStatus = 'loading';
    this.options = defaultOptions();
    this.phase = 'idle';
    this.isPaused = false;
    this.isStopping = false;
    this.imported = 0;
    this.duplicates = 0;
    this.trashed = 0;
    this.failures.clear();
    this.currentItem = undefined;
    this.currentAlbum = '';
    this.albumsDone = 0;
    this.albumsUpToDate = false;
    this.albumFailures.clear();
    this.bytesPerSecond = undefined;
  }
}

export const takeoutImportManager = new TakeoutImportManager();
