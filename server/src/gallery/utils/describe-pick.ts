/** Two photos within this time of each other show the same moment, as in the memories' piles. */
const SAME_MOMENT_MS = 20_000;

type Photo = { id: string; localDateTime: Date | string; isFavorite: boolean };

/**
The photos to start from, the best first, so that any number of them from the start is a good choice: what matches best and
the viewer's favorites, spread over the whole time, and one of every moment before a second of any.
`isRanked`: they come in the order they match; else their order says nothing.
*/
export const pickPhotos = <T extends Photo>(photos: T[], count: number, isRanked: boolean): T[] => {
  const byTime = photos
    .map((photo, rank) => ({
      photo,
      at: new Date(photo.localDateTime).getTime(),
      worth: (isRanked ? 1 - rank / photos.length : 0.5) + (photo.isFavorite ? 0.5 : 0),
      gap: Infinity,
      isAlike: false,
    }))
    .toSorted((a, b) => a.at - b.at)
    .map((one, place) => ({ ...one, place }));

  const picked: T[] = [];
  const left = new Set(byTime);
  while (picked.length < count && left.size > 0) {
    // As far from what is there as an even spread would have it is far enough.
    const even = Math.max(1, byTime.length / (picked.length + 1));
    let best: (typeof byTime)[number] | undefined;
    let most = -Infinity;
    for (const one of left) {
      const value = one.worth + Math.min(1, one.gap / even) - (one.isAlike ? 10 : 0);
      if (value > most) {
        [best, most] = [one, value];
      }
    }
    left.delete(best!);
    picked.push(best!.photo);
    for (const one of left) {
      one.gap = Math.min(one.gap, Math.abs(one.place - best!.place));
      one.isAlike ||= Math.abs(one.at - best!.at) <= SAME_MOMENT_MS;
    }
  }
  return picked;
};
