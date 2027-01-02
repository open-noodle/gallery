import { Server, createServer } from 'node:http';
import { AddressInfo, Socket } from 'node:net';
import { S3StorageBackend } from 'src/backends/s3-storage.backend.js';

// A NAS whose disk or network share hangs takes the connection and never replies. The SDK's own default is to wait for
// as long as the server keeps the connection open, which would keep the nightly retry, and with it its queue, busy.
describe('S3StorageBackend with a server that never answers', () => {
  let server: Server;
  let requests = 0;
  const sockets = new Set<Socket>();

  const newBackend = (socketTimeout?: number) =>
    new S3StorageBackend({
      bucket: 'bucket',
      region: 'us-east-1',
      endpoint: `http://127.0.0.1:${(server.address() as AddressInfo).port}`,
      accessKeyId: 'test',
      secretAccessKey: 'test',
      presignedUrlExpiry: 3600,
      serveMode: 'redirect',
      socketTimeout,
    });

  beforeAll(async () => {
    server = createServer((request) => {
      requests++;
      request.resume();
    });
    server.on('connection', (socket) => {
      sockets.add(socket);
      socket.on('close', () => sockets.delete(socket));
    });
    await new Promise<void>((resolve) => server.listen(0, '127.0.0.1', resolve));
  });

  beforeEach(() => {
    requests = 0;
  });

  afterAll(async () => {
    for (const socket of sockets) {
      socket.destroy();
    }
    await new Promise<void>((resolve) => server.close(() => resolve()));
  });

  it.each([
    ['exists', (backend: S3StorageBackend) => backend.exists('photo.jpg')],
    ['put', (backend: S3StorageBackend) => backend.put('photo.jpg', Buffer.from('photo'))],
  ])('ends %s after the socket timeout, and the attempts the SDK makes of it', async (_, call) => {
    await expect(call(newBackend(100))).rejects.toMatchObject({ name: 'TimeoutError' });

    expect(requests).toBe(3);
  });

  it('waits when no timeout is set, as for everything else that uses S3', async () => {
    const waited = Symbol('still waiting');
    const answer = newBackend().exists('photo.jpg');
    answer.catch(() => {}); // the end of this test closes the connection

    await expect(Promise.race([answer, new Promise((resolve) => setTimeout(resolve, 1000, waited))])).resolves.toBe(
      waited,
    );

    expect(requests).toBe(1);
  });
});
