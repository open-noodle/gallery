import type { AssetVisibility } from '@immich/sdk';

export type OnArchive = (ids: string[], visibility: AssetVisibility) => void;
