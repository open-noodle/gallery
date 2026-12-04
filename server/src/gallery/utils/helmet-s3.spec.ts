import type { HelmetOptions } from 'helmet';
import { readFileSync } from 'node:fs';
import { join } from 'node:path';
import { describe, expect, it } from 'vitest';
import { s3MediaOrigins, withS3MediaSources } from 'src/gallery/utils/helmet-s3.js';

const stockPolicy = (): HelmetOptions =>
  JSON.parse(readFileSync(join(import.meta.dirname, '..', '..', '..', 'helmet.json')).toString()) as HelmetOptions;

const directivesOf = (config: HelmetOptions) => {
  const csp = config.contentSecurityPolicy;
  if (!csp || typeof csp === 'boolean' || !csp.directives) {
    throw new Error('no CSP directives');
  }
  return csp.directives as Record<string, string[] | null>;
};

const minio = {
  bucket: 'photos',
  region: 'us-east-1',
  endpoint: 'https://s3.example.com:9000/',
  serveMode: 'redirect' as const,
};

describe('s3MediaOrigins', () => {
  it('uses the endpoint origin for a custom endpoint (path style)', () => {
    expect(s3MediaOrigins(minio)).toEqual(['https://s3.example.com:9000']);
  });

  it('uses the AWS bucket hosts when no endpoint is set', () => {
    expect(s3MediaOrigins({ ...minio, endpoint: undefined, region: 'eu-central-1' })).toEqual([
      'https://photos.s3.eu-central-1.amazonaws.com',
      'https://s3.eu-central-1.amazonaws.com',
    ]);
  });

  it('adds nothing in proxy mode, without a bucket, or for an unparsable endpoint', () => {
    expect(s3MediaOrigins({ ...minio, serveMode: 'proxy' })).toEqual([]);
    expect(s3MediaOrigins({ ...minio, bucket: '' })).toEqual([]);
    expect(s3MediaOrigins({ ...minio, endpoint: 'not a url' })).toEqual([]);
  });
});

describe('withS3MediaSources', () => {
  it('adds the storage origin to the media directives of the stock policy and nothing else', () => {
    const before = directivesOf(stockPolicy());
    const after = directivesOf(withS3MediaSources(stockPolicy(), minio));

    for (const directive of ['img-src', 'media-src', 'connect-src']) {
      expect(after[directive]).toEqual([...before[directive]!, 'https://s3.example.com:9000']);
    }
    const untouched = Object.keys(before).filter((d) => !['img-src', 'media-src', 'connect-src'].includes(d));
    for (const directive of untouched) {
      expect(after[directive]).toEqual(before[directive]);
    }
  });

  it('returns the policy unchanged in proxy mode', () => {
    const config = stockPolicy();
    expect(withS3MediaSources(config, { ...minio, serveMode: 'proxy' })).toBe(config);
  });

  it('does not add an origin twice', () => {
    const once = withS3MediaSources(stockPolicy(), minio);
    expect(directivesOf(withS3MediaSources(once, minio))['img-src']).toEqual(directivesOf(once)['img-src']);
  });

  it('leaves a policy without a CSP alone', () => {
    const config: HelmetOptions = { contentSecurityPolicy: false };
    expect(withS3MediaSources(config, minio)).toBe(config);
  });
});
