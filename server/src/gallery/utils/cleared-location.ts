import type { Tags } from 'exiftool-vendored';
import type z from 'zod';

/*
A cleared location. The metadata extraction merges the sidecar over the original, so removing the position from the
sidecar alone brings back the one inside the original file. The sidecar therefore also gets XMP's own mark for "no
position", `exif:GPSStatus` "V" (measurement void), which other software reads the same way.
*/
const NO_POSITION = 'Measurement Void';

type LocationTags = Pick<Tags, 'GPSLatitude' | 'GPSLongitude' | 'GPSStatus'>;

/** What to assign when `tags` carries a location; exiftool removes a tag set to null, but only with `=`, not `^=`. */
export const locationTagsToWrite = ({ GPSLatitude, GPSLongitude }: LocationTags): Record<string, unknown> => {
  if (GPSLatitude === undefined || GPSLongitude === undefined) {
    return {};
  }

  return GPSLatitude === null || GPSLongitude === null
    ? { GPSLatitude: null, GPSLongitude: null, 'GPSStatus^': NO_POSITION }
    : { 'GPSLatitude^': GPSLatitude, 'GPSLongitude^': GPSLongitude, GPSStatus: null };
};

/** Drops the original's position from the merged `tags` when the sidecar says there is none. */
export const withoutClearedLocation = <T extends LocationTags>(tags: T, sidecar: LocationTags | null): T => {
  if (sidecar?.GPSStatus !== NO_POSITION || sidecar.GPSLatitude !== undefined || sidecar.GPSLongitude !== undefined) {
    return tags;
  }

  return { ...tags, GPSLatitude: undefined, GPSLongitude: undefined };
};

/** Null clears both coordinates; one null beside a number is refused as it was before null had a meaning. */
export const clearsWholeLocation = (
  location: { latitude?: number | null; longitude?: number | null },
  ctx: z.RefinementCtx,
) => {
  for (const [key, other] of [
    ['latitude', 'longitude'],
    ['longitude', 'latitude'],
  ] as const) {
    if (location[key] === null && typeof location[other] === 'number') {
      ctx.addIssue({ code: 'custom', path: [key], message: 'Invalid input: expected number, received null' });
    }
  }
};
