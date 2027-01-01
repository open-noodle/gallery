import type { TimelineDate, TimelineDateTime, TimelineYearMonth } from '#lib/utils/timeline-util.ts';
import type { AssetStackResponseDto, AssetVisibility } from '@immich/sdk';

export type ViewportTopMonth = TimelineYearMonth | undefined | 'lead-in' | 'lead-out';

export type AssetApiGetTimeBucketsRequest = Parameters<typeof import('@immich/sdk').getTimeBuckets>[0];
export type AssetApiGetTimeBucketRequest = Parameters<typeof import('@immich/sdk').getTimeBucket>[0];

export type TimelineGrouping = 'year' | 'month' | 'day';
export const DEFAULT_TIMELINE_GROUPING: TimelineGrouping = 'day';
/**
`assetId` narrows it to one photo; `mark` points the month out once it is in view. With `nearest` the closest match in
time will do, and a photo goes to `offset` from the top of the view.
*/
export type TimelineTemporalAnchor = {
  year: number;
  month?: number;
  assetId?: string;
  mark?: boolean;
  nearest?: { date?: TimelineDateTime; offset?: number };
};

export type TimelineManagerOptions = Omit<AssetApiGetTimeBucketsRequest, 'bucketSize' | 'size'> & {
  grouping?: TimelineGrouping;
  timelineAlbumId?: string;
  timelineSpaceId?: string;
  deferInit?: boolean;
  assetFilter?: Set<string>;
};

export type TimelineBucketDate = { year: number; month?: number; day?: number };

export type AssetDescriptor = { id: string };

export type Direction = 'earlier' | 'later';

export type TimelineAsset = {
  id: string;
  ownerId: string;
  tags?: string[];
  ratio: number;
  thumbhash: string | null;
  localDateTime: TimelineDateTime;
  createdAt: TimelineDateTime;
  fileCreatedAt: TimelineDateTime;
  visibility: AssetVisibility;
  isFavorite: boolean;
  isTrashed: boolean;
  isVideo: boolean;
  isImage: boolean;
  stack: AssetStackResponseDto | null;
  duration: number | null;
  projectionType: string | null;
  livePhotoVideoId: string | null;
  city: string | null;
  country: string | null;
  people: string[] | null;
  latitude?: number | null;
  longitude?: number | null;
};

export type MoveAsset = { asset: TimelineAsset; date: TimelineDate };

export interface Viewport {
  width: number;
  height: number;
}

interface AddAsset {
  type: 'add';
  values: TimelineAsset[];
}

interface UpdateAsset {
  type: 'update';
  values: TimelineAsset[];
}

interface DeleteAsset {
  type: 'delete';
  values: string[];
}

interface TrashAssets {
  type: 'trash';
  values: string[];
}

export type PendingChange = AddAsset | UpdateAsset | DeleteAsset | TrashAssets;

export type ScrubberMonth = {
  height: number;
  assetCount: number;
  year: number;
  month: number;
  title: string;
};

export interface UpdateGeometryOptions {
  invalidateHeight: boolean;
  noDefer?: boolean;
}
