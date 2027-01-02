import { createHash } from 'node:crypto';
import { IncomingMessage, Server, ServerResponse, createServer } from 'node:http';
import { AddressInfo } from 'node:net';
import { Readable } from 'node:stream';
import { buffer } from 'node:stream/consumers';
import { S3StorageBackend } from 'src/backends/s3-storage.backend.js';
import { hasSameContents } from 'src/gallery/utils/same-contents.js';
import type { StorageBackend } from 'src/interfaces/storage-backend.interface.js';

const MiB = 1024 ** 2;
const md5 = (data: Buffer) => createHash('md5').update(data).digest();

/** what S3 gives as the ETag of an object that was sent in these parts */
const multipartETag = (parts: Buffer[]) => {
  const digests = parts.map((part) => md5(part));
  return `${md5(Buffer.concat(digests)).toString('hex')}-${parts.length}`;
};

// The real client sends the files, to a server that keeps them and answers as S3 does. So these tests also fail when
// the SDK begins to send a file in parts of another size.
describe(hasSameContents.name, () => {
  let server: Server;
  let s3: S3StorageBackend;
  let object: { data: Buffer; etag: string | undefined };
  let parts: Buffer[];
  let reads: number;

  const answer = async (request: IncomingMessage, response: ServerResponse) => {
    const { searchParams } = new URL(request.url!, 'http://localhost');
    const body = await buffer(request);
    const part = Number(searchParams.get('partNumber'));
    switch (request.method) {
      case 'PUT': {
        const etag = md5(body).toString('hex');
        if (part) {
          parts[part - 1] = body;
        } else {
          object = { data: body, etag };
        }
        return response.setHeader('etag', `"${etag}"`).end();
      }
      case 'POST': {
        if (searchParams.has('uploads')) {
          return response.end('<InitiateMultipartUploadResult><UploadId>1</UploadId></InitiateMultipartUploadResult>');
        }
        object = { data: Buffer.concat(parts), etag: multipartETag(parts) };
        return response.end('<CompleteMultipartUploadResult></CompleteMultipartUploadResult>');
      }
      case 'GET': {
        reads++;
        return response.end(object.data);
      }
      default: {
        if (object.etag) {
          response.setHeader('etag', `"${object.etag}"`);
        }
        return response.setHeader('content-length', object.data.length).end();
      }
    }
  };

  beforeAll(async () => {
    server = createServer((request, response) => void answer(request, response));
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    s3 = new S3StorageBackend({
      bucket: 'bucket',
      region: 'us-east-1',
      endpoint: `http://127.0.0.1:${(server.address() as AddressInfo).port}`,
      accessKeyId: 'test',
      secretAccessKey: 'test',
      presignedUrlExpiry: 3600,
      serveMode: 'redirect',
    });
  });

  afterAll(() => {
    server.closeAllConnections();
    return new Promise((resolve) => server.close(resolve));
  });

  beforeEach(() => {
    parts = [];
    reads = 0;
  });

  const newData = (size: number) => Buffer.alloc(size, 'some contents of no fixed length, ');
  const change = (data: Buffer) => {
    const changed = Buffer.from(data);
    changed[changed.length - 1] ^= 1;
    return changed;
  };
  // in pieces that do not end where a part does
  const toStream = (data: Buffer) =>
    Readable.from(
      Array.from({ length: Math.ceil(data.length / 999_999) }, (_, i) => data.subarray(i * 999_999, (i + 1) * 999_999)),
    );

  const compare = async (data: Buffer) => {
    const disk = { get: () => Promise.resolve({ stream: toStream(data) }) } as unknown as StorageBackend;
    const files = [
      { backend: disk, path: '/data/file', size: data.length },
      { backend: s3, path: 'file', ...(await s3.stat('file')) },
    ];
    const [toS3, toDisk] = [await hasSameContents(files[0], files[1]), await hasSameContents(files[1], files[0])];
    expect(toDisk).toBe(toS3);
    return toS3;
  };

  it.each([
    { name: 'an empty file', size: 0, parts: 0 },
    { name: 'a file that is sent as a whole', size: 5 * MiB, parts: 0 },
    { name: 'a file that is sent in parts', size: 12 * MiB, parts: 3 },
    { name: 'a file that fills its last part', size: 10 * MiB, parts: 2 },
  ])('should tell from the ETag alone that $name is the same', async ({ size, parts: count }) => {
    const data = newData(size);
    await s3.put('file', toStream(data));
    expect(parts).toHaveLength(count);

    await expect(compare(data)).resolves.toBe(true);

    expect(reads).toBe(0);
  });

  it.each([5 * MiB, 12 * MiB])('should find one other byte in a file of %i bytes', async (size) => {
    const data = newData(size);
    await s3.put('file', toStream(data));

    await expect(compare(change(data))).resolves.toBe(false);
  });

  const data = newData(12 * MiB);
  it.each([
    {
      how: 'is not about its contents, as with a key of its own in KMS',
      etag: md5(Buffer.from('other')).toString('hex'),
    },
    { how: 'is for parts of another size', etag: multipartETag([data.subarray(0, 8 * MiB), data.subarray(8 * MiB)]) },
    { how: 'is missing', etag: undefined },
  ])('should read the object when its ETag $how', async ({ etag }) => {
    object = { data, etag };

    await expect(compare(data)).resolves.toBe(true);
    await expect(compare(change(data))).resolves.toBe(false);

    expect(reads).toBe(4);
  });
});
