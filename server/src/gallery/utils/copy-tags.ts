import type { Tags } from 'exiftool-vendored';
import { isNil, omitBy } from 'lodash-es';
import type { AssetJobRepository } from 'src/repositories/asset-job.repository.js';
import { mergeTimeZone } from 'src/utils/date.js';

type ExifInfo = NonNullable<Awaited<ReturnType<AssetJobRepository['getForGenerateThumbnailJob']>>>['exifInfo'];

/**
What a rendered copy of a photo carries in its own file, so that it lands beside the original on the timeline and the
map, here and anywhere it is downloaded to. Read from the database rather than the original file: that has the date,
place and description as the user last changed them.
*/
export const getCopyTags = (exif: ExifInfo, { isOwner }: { isOwner: boolean }): Partial<Tags> => {
  const date = mergeTimeZone(exif.dateTimeOriginal, exif.timeZone ?? 'UTC');
  const hasPlace = exif.latitude !== null && exif.longitude !== null;

  const tags = {
    // Without a time zone what is stored is the camera's clock, as if in UTC; an offset would claim to know more.
    DateTimeOriginal: exif.timeZone ? date?.toISO() : date?.toFormat("yyyy-MM-dd'T'HH:mm:ss.SSS"),
    OffsetTimeOriginal: exif.timeZone ? date?.toFormat('ZZ') : undefined,
    SubSecTimeOriginal: date?.toFormat('SSS'),
    GPSLatitude: hasPlace ? exif.latitude : undefined,
    GPSLongitude: hasPlace ? exif.longitude : undefined,
    // A JPEG keeps the size and the direction apart, and exiftool writes the direction only when asked.
    GPSLatitudeRef: hasPlace ? (exif.latitude! < 0 ? 'S' : 'N') : undefined,
    GPSLongitudeRef: hasPlace ? (exif.longitude! < 0 ? 'W' : 'E') : undefined,
    Make: exif.make,
    Model: exif.model,
    LensModel: exif.lensModel,
    FNumber: exif.fNumber,
    FocalLength: exif.focalLength,
    ISO: exif.iso,
    ExposureTime: exif.exposureTime,
    Description: exif.description || undefined,
    ImageDescription: exif.description || undefined,
    // Tags and stars are how a person sorts their own library.
    Rating: isOwner ? exif.rating : undefined,
    TagsList: isOwner ? exif.tags : undefined,
  };
  return omitBy(tags, isNil) as Partial<Tags>;
};
