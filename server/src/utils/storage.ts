const MEDIA_LOCATION_CANDIDATES = ['/data', '/usr/src/app/upload'];
const MEDIA_LOCATION_FALLBACK = '/usr/src/app/upload';

export const detectMediaLocation = (mediaLocation: string | undefined, exists: (path: string) => boolean): string => {
  if (mediaLocation) {
    return mediaLocation;
  }

  const targets: string[] = [];

  for (const candidate of MEDIA_LOCATION_CANDIDATES) {
    if (exists(candidate)) {
      targets.push(candidate);
    }
  }

  if (targets.length === 1) {
    return targets[0];
  }

  return MEDIA_LOCATION_FALLBACK;
};
