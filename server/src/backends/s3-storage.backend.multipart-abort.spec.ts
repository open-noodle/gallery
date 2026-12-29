import { IncomingMessage, Server, ServerResponse, createServer } from 'node:http';
import { AddressInfo, Socket } from 'node:net';
import { Readable } from 'node:stream';
import { afterAll, beforeAll, describe, expect, it } from 'vitest';
import { S3StorageBackend } from 'src/backends/s3-storage.backend.js';

// `put` hands the upload to the AWS SDK's `Upload`, which waits for the parts in flight before it aborts the multipart
// upload and rejects. A caller that deletes the key after a failed `put` relies on that: no part may land later.
//
// An in-process fake S3 endpoint records every multipart request with the time it arrived and the time it was
// answered, so the test can tell whether a part is still in flight (or lands) after `put` rejected.

type Entry = { kind: string; part?: number; start: number; end?: number };

const MIB = 1024 * 1024;
const PART_BYTES = 5 * MIB;
const PARTS = 6;
const FAILING_PART = 2;
const SLOW_PART_MS = 150;

const xml = (body: string) => `<?xml version="1.0" encoding="UTF-8"?>${body}`;

describe('S3StorageBackend.put when a part of a multipart upload fails', () => {
  let server: Server;
  let endpoint: string;
  const sockets = new Set<Socket>();
  let log: Entry[] = [];
  let t0 = 0;
  const now = () => Date.now() - t0;

  const handle = (request: IncomingMessage, response: ServerResponse) => {
    const url = new URL(request.url ?? '/', 'http://127.0.0.1');
    const method = request.method;
    const part = Number(url.searchParams.get('partNumber')) || undefined;
    const kind =
      method === 'POST' && url.searchParams.has('uploads')
        ? 'create'
        : method === 'PUT' && part
          ? 'part'
          : method === 'POST' && url.searchParams.has('uploadId')
            ? 'complete'
            : method === 'DELETE' && url.searchParams.has('uploadId')
              ? 'abort'
              : 'other';
    const entry: Entry = { kind, part, start: now() };
    log.push(entry);

    const reply = (status: number, body: string, headers: Record<string, string> = {}) => {
      response.writeHead(status, { 'content-type': 'application/xml', ...headers });
      response.end(body, () => {
        entry.end = now();
      });
    };

    // answer only after the request body was read, so the SDK never sees a reply before it finished sending
    request.on('error', () => {});
    request.resume();
    request.on('end', () => {
      switch (kind) {
        case 'create': {
          reply(
            200,
            xml('<InitiateMultipartUploadResult><UploadId>upload-1</UploadId></InitiateMultipartUploadResult>'),
          );
          break;
        }
        case 'part': {
          if (part === FAILING_PART) {
            reply(403, xml('<Error><Code>AccessDenied</Code><Message>denied</Message></Error>'));
          } else {
            setTimeout(() => reply(200, '', { etag: `"etag-${part}"` }), SLOW_PART_MS);
          }
          break;
        }
        case 'complete': {
          reply(200, xml('<CompleteMultipartUploadResult><ETag>"x"</ETag></CompleteMultipartUploadResult>'));
          break;
        }
        case 'abort': {
          reply(204, '');
          break;
        }
        default: {
          reply(200, '');
        }
      }
    });
  };

  beforeAll(async () => {
    server = createServer(handle);
    server.on('connection', (socket) => {
      sockets.add(socket);
      socket.on('close', () => sockets.delete(socket));
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
    endpoint = `http://127.0.0.1:${(server.address() as AddressInfo).port}`;
  });

  afterAll(async () => {
    for (const socket of sockets) {
      socket.destroy();
    }
    await new Promise<void>((resolve) => server.close(() => resolve()));
  });

  const newBackend = () =>
    new S3StorageBackend({
      bucket: 'bucket',
      region: 'us-east-1',
      endpoint,
      accessKeyId: 'test',
      secretAccessKey: 'test',
      presignedUrlExpiry: 3600,
      serveMode: 'redirect',
    });

  it('leaves no part request running, and none landing after the abort', async () => {
    log = [];
    t0 = Date.now();
    const backend = newBackend();

    let produced = 0;
    const total = PARTS * PART_BYTES - 1024; // a short last part
    const body = new Readable({
      read() {
        const size = Math.min(MIB, total - produced);
        if (size <= 0) {
          body.push(null);
          return;
        }
        produced += size;
        body.push(Buffer.alloc(size));
      },
    });

    await expect(backend.put('upload/video.mp4', body)).rejects.toMatchObject({ name: 'AccessDenied' });
    const rejectedAt = now();
    await new Promise((resolve) => setTimeout(resolve, SLOW_PART_MS * 3)); // let any straggler show itself

    const parts = log.filter((entry) => entry.kind === 'part');
    const abort = log.find((entry) => entry.kind === 'abort');
    const summary = log.map((entry) => `${entry.kind}${entry.part ?? ''}@${entry.start}-${entry.end ?? '?'}`).join(' ');

    // the multipart upload was aborted exactly once, and nothing was completed
    expect(abort, summary).toBeDefined();
    expect(log.filter((entry) => entry.kind === 'abort')).toHaveLength(1);
    expect(
      log.some((entry) => entry.kind === 'complete'),
      summary,
    ).toBe(false);

    // no part request still running when put rejected
    expect(
      parts.filter((entry) => entry.end === undefined || entry.end > rejectedAt),
      `parts still in flight after put rejected at ${rejectedAt}: ${summary}`,
    ).toEqual([]);

    // no part answered (stored) after the abort reached the server
    expect(
      parts.filter((entry) => (entry.end ?? 0) > (abort?.start ?? 0)),
      `parts stored after the abort: ${summary}`,
    ).toEqual([]);

    // the source is released, not left to be read on
    expect(body.destroyed).toBe(true);
  }, 30_000);

  it('aborts after the parts in flight settled when the source stream errors', async () => {
    log = [];
    t0 = Date.now();
    let produced = 0;
    const body = new Readable({
      read() {
        if (produced >= 3 * PART_BYTES) {
          body.destroy(new Error('source reset'));
          return;
        }
        produced += MIB;
        body.push(Buffer.alloc(MIB));
      },
    });

    await expect(newBackend().put('upload/video.mp4', body)).rejects.toThrow('source reset');
    const rejectedAt = now();
    await new Promise((resolve) => setTimeout(resolve, SLOW_PART_MS * 3));

    const parts = log.filter((entry) => entry.kind === 'part' && entry.part !== FAILING_PART);
    const abort = log.find((entry) => entry.kind === 'abort');
    const summary = log.map((entry) => `${entry.kind}${entry.part ?? ''}@${entry.start}-${entry.end ?? '?'}`).join(' ');
    expect(abort, summary).toBeDefined();
    expect(
      parts.filter((entry) => entry.end === undefined || entry.end > rejectedAt),
      summary,
    ).toEqual([]);
    expect(
      parts.filter((entry) => (entry.end ?? 0) > (abort?.start ?? 0)),
      summary,
    ).toEqual([]);
  }, 30_000);
});
