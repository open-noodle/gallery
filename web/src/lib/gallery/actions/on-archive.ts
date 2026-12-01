import type { AssetVisibility } from '@immich/sdk';

export type OnFavorite = (ids: string[], favorite: boolean) => void;
export type OnArchive = (ids: string[], visibility: AssetVisibility) => void;
