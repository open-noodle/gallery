import type { CropGuide } from '#lib/gallery/edit/crop-guides.ts';
import { persisted } from 'svelte-persisted-store';

export const videoViewerVolume = persisted<number>('video-viewer-volume', 1, {});
export const videoViewerMuted = persisted<boolean>('video-viewer-muted', false, {});

/** The photo editor shows every slider, the histogram and the history, not only the one-tap looks. */
export const editorShowsEverything = persisted<boolean>('editor-shows-everything', false, {});

/** The lines over the crop, and which way up they are. */
export const editorCropGuide = persisted<{ guide: CropGuide; turn: number }>('editor-crop-guide', {
  guide: 'thirds',
  turn: 0,
});

/** A signature for the photo editor, on this device only: its lines as parts of its box, and the shape of that box. */
export const editorSignature = persisted<{ strokes: number[][]; ratio: number } | null>('editor-signature', null);

/** The stickers used last, the newest first, and the skin tone to show them in. */
export const editorStickers = persisted<string[]>('editor-stickers', []);
export const editorStickerTone = persisted<number>('editor-sticker-tone', 0);

export enum PeopleSortBy {
  PhotoCount = 'photoCount',
  Name = 'name',
}

export enum PeopleFilterBy {
  All = 'All',
  People = 'People',
  Pets = 'Pets',
}

export interface PeopleViewSettings {
  sortBy: PeopleSortBy;
  /** People-page type filter. Persisted alongside sortBy; older stored objects have no value. */
  filterBy?: PeopleFilterBy;
}

// Same serializer as upstream's (module-private) persistedObject: stored fields merge over the defaults.
const defaultPeopleViewSettings: PeopleViewSettings = { sortBy: PeopleSortBy.PhotoCount, filterBy: PeopleFilterBy.All };
export const peopleViewSettings = persisted<PeopleViewSettings>('people-view-settings', defaultPeopleViewSettings, {
  serializer: {
    parse: (text) => ({ ...defaultPeopleViewSettings, ...JSON.parse(text ?? null) }),
    stringify: JSON.stringify,
  },
});

/**
Whether the asset-viewer Info panel crops each person's avatar out of the photo on screen
(`true`, the long-standing behaviour) or shows their profile face instead (`false`).

Defaults to `true` so nothing changes visually on upgrade. The setting is deliberately inert
for a viewer with no reachable profile face — see resolvePersonAvatar in $lib/utils/person-avatar.
*/
export const cropFacesFromAsset = persisted<boolean>('crop-faces-from-asset', true, {});

/** Whether timeline thumbnails mark photos that are in one of the user's spaces (SpaceBadge). On by default. */
export const showSpaceBadges = persisted<boolean>('show-space-badges', true, {});

/** Every page with a filter panel opens it closed. Off by default: the panel stays as it was left. */
export const filterPanelStartsClosed = persisted<boolean>('filter-panel-starts-closed', false, {});

export const recentSpacesDropdown = persisted<boolean>('recent-spaces-open', true, {});

export const recentSpaceAlbumsExpanded = persisted<Record<string, boolean>>('recent-space-albums-open', {}, {});

export const isSpaceAlbumsExpanded = (state: Record<string, boolean>, spaceId: string): boolean => state[spaceId];

export const setSpaceAlbumsExpanded = (spaceId: string, expanded: boolean, validSpaceIds: string[]): void => {
  recentSpaceAlbumsExpanded.update((state) => {
    const valid = new Set(validSpaceIds);
    const next: Record<string, boolean> = {};
    for (const [id, value] of Object.entries(state)) {
      if (valid.has(id)) {
        next[id] = value;
      }
    }
    next[spaceId] = expanded;
    return next;
  });
};
