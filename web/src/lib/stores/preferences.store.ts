import { defaultLang } from '#lib/constants.ts';
import { convertBCP47, getPreferredLocale } from '#lib/utils/i18n.ts';
import { persisted } from 'svelte-persisted-store';
import { derived } from 'svelte/store';
import { browser } from '$app/env';

// Locale to use for formatting dates, numbers, etc.
export const localeSetting = persisted('locale', 'default', {
  serializer: {
    parse: (text) => convertBCP47(text) || 'default',
    stringify: (object = '') => object,
  },
});

const browserLocale = browser ? navigator.language : defaultLang.code;
export const locale = derived(localeSetting, (value) => (value === 'default' ? browserLocale : value));

const preferredLocale = browser ? getPreferredLocale() : undefined;
export const lang = persisted<string>('lang', preferredLocale || defaultLang.code, {
  serializer: {
    parse: (text) => convertBCP47(text),
    stringify: (object = '') => object,
  },
});

export interface MapSettings {
  allowDarkMode: boolean;
  includeArchived: boolean;
  onlyFavorites: boolean;
  withPartners: boolean;
  withSharedAlbums: boolean;
  showAssetPanel: boolean;
  relativeDate: string;
  dateAfter?: string;
  dateBefore?: string;
}

const defaultMapSettings = {
  allowDarkMode: true,
  includeArchived: false,
  onlyFavorites: false,
  withPartners: false,
  withSharedAlbums: false,
  showAssetPanel: false,
  relativeDate: '',
};

const persistedObject = <T>(key: string, defaults: T) =>
  persisted<T>(key, defaults, {
    serializer: {
      parse: (text) => ({ ...defaults, ...JSON.parse(text ?? null) }),
      stringify: JSON.stringify,
    },
  });

export const mapSettings = persistedObject<MapSettings>('map-settings', defaultMapSettings);

export const videoViewerVolume = persisted<number>('video-viewer-volume', 1, {});
export const videoViewerMuted = persisted<boolean>('video-viewer-muted', false, {});

export interface AlbumViewSettings {
  view: string;
  filter: string;
  groupBy: string;
  groupOrder: string;
  sortBy: string;
  sortOrder: string;
  collapsedGroups: {
    // Grouping Option => Array<Group ID>
    [group: string]: string[];
  };
}

export interface PlacesViewSettings {
  groupBy: string;
  collapsedGroups: {
    // Grouping Option => Array<Group ID>
    [group: string]: string[];
  };
}

export enum SortOrder {
  Asc = 'asc',
  Desc = 'desc',
}

export enum AlbumViewMode {
  Cover = 'Cover',
  List = 'List',
}

export enum AlbumFilter {
  All = 'All',
  Owned = 'Owned',
  Shared = 'Shared',
}

export enum AlbumGroupBy {
  None = 'None',
  Year = 'Year',
  Owner = 'Owner',
}

export enum AlbumSortBy {
  Title = 'Title',
  ItemCount = 'ItemCount',
  DateModified = 'DateModified',
  DateCreated = 'DateCreated',
  MostRecentPhoto = 'MostRecentPhoto',
  OldestPhoto = 'OldestPhoto',
}

export const albumViewSettings = persisted<AlbumViewSettings>('album-view-settings', {
  view: AlbumViewMode.Cover,
  filter: AlbumFilter.All,
  groupBy: AlbumGroupBy.Year,
  groupOrder: SortOrder.Desc,
  sortBy: AlbumSortBy.MostRecentPhoto,
  sortOrder: SortOrder.Desc,
  collapsedGroups: {},
});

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

export const peopleViewSettings = persistedObject<PeopleViewSettings>('people-view-settings', {
  sortBy: PeopleSortBy.PhotoCount,
  filterBy: PeopleFilterBy.All,
});

export enum PlacesGroupBy {
  None = 'None',
  Country = 'Country',
}

export const placesViewSettings = persisted<PlacesViewSettings>('places-view-settings', {
  groupBy: PlacesGroupBy.None,
  collapsedGroups: {},
});

export const showDeleteModal = persisted<boolean>('delete-confirm-dialog', true, {});

export const alwaysLoadOriginalFile = persisted<boolean>('always-load-original-file', false, {});

export const playVideoThumbnailOnHover = persisted<boolean>('play-video-thumbnail-on-hover', true, {});

export const loopVideo = persisted<boolean>('loop-video', true, {});

export const autoPlayVideo = persisted<boolean>('auto-play-video', true, {});

export const alwaysLoadOriginalVideo = persisted<boolean>('always-load-original-video', false, {});

/**
 * Whether the asset-viewer Info panel crops each person's avatar out of the photo on screen
 * (`true`, the long-standing behaviour) or shows their profile face instead (`false`).
 *
 * Defaults to `true` so nothing changes visually on upgrade. The setting is deliberately inert
 * for a viewer with no reachable profile face — see resolvePersonAvatar in $lib/utils/person-avatar.
 */
export const cropFacesFromAsset = persisted<boolean>('crop-faces-from-asset', true, {});

export const recentAlbumsDropdown = persisted<boolean>('recent-albums-open', true, {});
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

export const hideBackupsReminder = persisted<boolean>('hide-backups-reminder', false, {});
