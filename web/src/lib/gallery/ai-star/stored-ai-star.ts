/**
`asset`, with the star of the `stored` copy when it does not mention one. A live `on_asset_update` event does not: the
server reads the stars only for the pages and the photo it is asked for.
*/
export const withStoredAiStar = <T extends { isAiStarred?: boolean }>(
  asset: T,
  stored: { isAiStarred?: boolean },
): T =>
  asset.isAiStarred === undefined && stored.isAiStarred !== undefined
    ? { ...asset, isAiStarred: stored.isAiStarred }
    : asset;
