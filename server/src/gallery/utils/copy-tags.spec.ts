import type { ExifDateTime } from 'exiftool-vendored';
import { copyFile, mkdtemp, rm, writeFile } from 'node:fs/promises';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { getCopyTags } from 'src/gallery/utils/copy-tags.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { MetadataRepository } from 'src/repositories/metadata.repository.js';

// A 1x1 JPEG
const PIXEL = Buffer.from(
  '/9j/4AAQSkZJRgABAQEASABIAAD/2wBDAAMCAgICAgMCAgIDAwMDBAYEBAQEBAgGBgUGCQgKCgkICQkKDA8MCgsOCwkJDRENDg8QEBEQCgwSExIQEw8QEBD/yQALCAABAAEBAREA/8wABgAQEAX/2gAIAQEAAD8A0s8g/9k=',
  'base64',
);

const exif = (overrides: Record<string, unknown> = {}) =>
  ({
    dateTimeOriginal: '2024-07-01T02:30:15.250Z',
    timeZone: 'America/New_York',
    latitude: -33.86,
    longitude: 151.2,
    make: 'Canon',
    model: 'EOS R5',
    lensModel: 'RF24-105mm',
    fNumber: 2.8,
    focalLength: 24.5,
    iso: 200,
    exposureTime: '1/250',
    description: 'Zoë am See',
    rating: 4,
    tags: ['trips/lake', 'summer'],
    ...overrides,
  }) as unknown as Parameters<typeof getCopyTags>[0];

describe('getCopyTags', () => {
  it('leaves out what the original does not have', () => {
    const nothing = Object.fromEntries(Object.keys(exif()).map((key) => [key, null]));
    expect(getCopyTags(exif(nothing), { isOwner: true })).toEqual({});
    expect(getCopyTags(exif({ ...nothing, description: '', latitude: 5 }), { isOwner: true })).toEqual({});
  });

  it("leaves out another member's stars and tags", () => {
    const tags = getCopyTags(exif(), { isOwner: false });
    expect(tags).not.toHaveProperty('Rating');
    expect(tags).not.toHaveProperty('TagsList');
    expect(tags).toMatchObject({ Description: 'Zoë am See', Make: 'Canon' });
  });

  it('keeps a place on the equator or the zero meridian', () => {
    expect(getCopyTags(exif({ latitude: 0, longitude: 0 }), { isOwner: true })).toMatchObject({
      GPSLatitude: 0,
      GPSLatitudeRef: 'N',
      GPSLongitude: 0,
      GPSLongitudeRef: 'E',
    });
  });

  describe('written to a file and read as an upload is', () => {
    const metadata = new MetadataRepository(LoggingRepository.create());
    let folder: string;

    beforeAll(async () => {
      folder = await mkdtemp(join(tmpdir(), 'copy-tags-'));
      await writeFile(join(folder, 'pixel.jpg'), PIXEL);
    });

    afterAll(async () => {
      await metadata.teardown();
      await rm(folder, { recursive: true });
    });

    const roundTrip = async (name: string, overrides?: Record<string, unknown>) => {
      const path = join(folder, `${name}.jpg`);
      await copyFile(join(folder, 'pixel.jpg'), path);
      await metadata.writeTags(path, getCopyTags(exif(overrides), { isOwner: true }));
      return metadata.readTags(path);
    };

    it('keeps the camera, the words and the place, south and west included', async () => {
      const tags = await roundTrip('all', { longitude: -70.6 });
      expect(tags).toMatchObject({
        GPSLatitude: -33.86,
        GPSLongitude: -70.6,
        Make: 'Canon',
        Model: 'EOS R5',
        LensModel: 'RF24-105mm',
        FNumber: 2.8,
        FocalLength: 24.5,
        ISO: 200,
        ExposureTime: '1/250',
        ImageDescription: 'Zoë am See',
        Rating: 4,
        TagsList: ['trips/lake', 'summer'],
      });
      expect(tags.Orientation).toBeUndefined();
    });

    it.each([
      { timeZone: 'America/New_York', local: '2024-06-30T22:30:15.250-04:00' },
      { timeZone: 'UTC+9', local: '2024-07-01T11:30:15.250+09:00' },
      { timeZone: 'UTC', local: '2024-07-01T02:30:15.250' },
    ])('keeps a moment near midnight on its own day in $timeZone', async ({ timeZone, local }) => {
      const tags = await roundTrip(timeZone.replaceAll(/\W/g, ''), { timeZone });
      expect(String(tags.SubSecDateTimeOriginal)).toContain(local);
    });

    it('keeps a date from before 1970', async () => {
      const tags = await roundTrip('old', { dateTimeOriginal: '1931-05-02T10:00:00.000Z', timeZone: 'UTC+1' });
      expect(String(tags.SubSecDateTimeOriginal)).toContain('1931-05-02T11:00:00');
    });

    it('does not claim to know a time zone the original does not have', async () => {
      const tags = await roundTrip('none', { timeZone: null, latitude: null });
      expect(tags.zone).toBeUndefined();
      const date = tags.SubSecDateTimeOriginal as ExifDateTime;
      expect(date.hasZone).toBe(false);
      expect(date.toISOString({ includeOffset: false })).toBe('2024-07-01T02:30:15.250');
    });
  });
});
