import type { HelmetOptions } from 'helmet';
import type { EnvData } from 'src/repositories/config.repository.js';

type S3Settings = Pick<EnvData['storage']['s3'], 'bucket' | 'region' | 'endpoint' | 'serveMode'>;

// Directives a browser checks when the server redirects a media request (thumbnail, preview, original, video) to
// a presigned S3 URL. The web app loads those through <img>, <video> and fetch().
const MEDIA_DIRECTIVES = ['img-src', 'media-src', 'connect-src'] as const;

/**
Origins a presigned S3 URL can point at, matching how `S3StorageBackend` builds its client: a custom endpoint is
addressed path style (`forcePathStyle`), so every URL is on the endpoint's origin; AWS itself is addressed
virtual-hosted style, falling back to path style for bucket names that are not valid host labels.
*/
export const s3MediaOrigins = ({ bucket, region, endpoint, serveMode }: S3Settings): string[] => {
  if (!bucket || serveMode !== 'redirect') {
    return [];
  }

  if (endpoint) {
    try {
      return [new URL(endpoint).origin];
    } catch {
      return [];
    }
  }

  return [`https://${bucket}.s3.${region}.amazonaws.com`, `https://s3.${region}.amazonaws.com`];
};

/**
Immich turns helmet on by default (immich-33837). Gallery's S3 redirect mode sends media requests to the storage
host, which the stock policy (`'self'` only) blocks, so its origin is added to the media directives. Proxy mode,
disk-only servers and policies without these directives are returned unchanged.
*/
export const withS3MediaSources = (config: HelmetOptions, s3: S3Settings): HelmetOptions => {
  const origins = s3MediaOrigins(s3);
  const csp = config.contentSecurityPolicy;
  if (origins.length === 0 || !csp || typeof csp === 'boolean' || !csp.directives) {
    return config;
  }

  const directives = { ...csp.directives };
  for (const directive of MEDIA_DIRECTIVES) {
    const sources = directives[directive];
    if (Array.isArray(sources)) {
      directives[directive] = [...sources, ...origins.filter((origin) => !sources.includes(origin))];
    }
  }

  return { ...config, contentSecurityPolicy: { ...csp, directives } };
};
