import { type LoginResponseDto } from '@immich/sdk';
import { createUserDto } from 'src/fixtures.js';
import { errorDto } from 'src/responses.js';
import { app, utils } from 'src/utils.js';
import request from 'supertest';
import { beforeAll, describe, expect, it } from 'vitest';

// Photos with music become a video (/films). ffmpeg makes it in the background, from what the caller sent.

const SAMPLE_RATE = 44_100;

/** A tone as a WAV file. */
const song = (seconds: number) => {
  const samples = SAMPLE_RATE * seconds;
  const file = Buffer.alloc(44 + samples * 2);
  file.write('RIFF', 0, 'latin1');
  file.writeUInt32LE(36 + samples * 2, 4);
  file.write('WAVEfmt ', 8, 'latin1');
  file.writeUInt32LE(16, 16);
  file.writeUInt16LE(1, 20);
  file.writeUInt16LE(1, 22);
  file.writeUInt32LE(SAMPLE_RATE, 24);
  file.writeUInt32LE(SAMPLE_RATE * 2, 28);
  file.writeUInt16LE(2, 32);
  file.writeUInt16LE(16, 34);
  file.write('data', 36, 'latin1');
  file.writeUInt32LE(samples * 2, 40);
  for (let index = 0; index < samples; index++) {
    file.writeInt16LE(Math.round(8000 * Math.sin((index * 2 * Math.PI * 440) / SAMPLE_RATE)), 44 + index * 2);
  }
  return file;
};

const make = (token: string, assetIds: string[], fields: Record<string, string> = {}, music?: Buffer) => {
  const builder = request(app).post('/films').set('Authorization', `Bearer ${token}`);
  void builder.field({ assetIds: JSON.stringify(assetIds), shape: 'square', hold: '1', ...fields });
  return music ? builder.attach('music', music, 'song') : builder;
};

const films = async (token: string) => {
  const { status, body } = await request(app).get('/films').set('Authorization', `Bearer ${token}`);
  expect(status).toBe(200);
  return body as { id: string; status: string; assetId: string | null }[];
};

describe('/films', () => {
  let admin: LoginResponseDto;
  let owner: LoginResponseDto;
  let other: LoginResponseDto;
  let photos: string[];
  let madeOfPhotos: string;

  const finished = async (id: string) => {
    await expect
      .poll(
        async () => {
          const all = await films(owner.accessToken);
          return all.find((film) => film.id === id)?.status;
        },
        {
          timeout: 90_000,
          interval: 500,
        },
      )
      .not.toBe('making');
    const all = await films(owner.accessToken);
    return all.find((film) => film.id === id)!;
  };

  beforeAll(async () => {
    await utils.resetDatabase();
    admin = await utils.adminSetup({ onboarding: false });
    [owner, other] = await Promise.all([
      utils.userSetup(admin.accessToken, createUserDto.create('film-owner')),
      utils.userSetup(admin.accessToken, createUserDto.create('film-other')),
    ]);
    const assets = await Promise.all([1, 2, 3].map(() => utils.createAsset(owner.accessToken)));
    photos = assets.map(({ id }) => id);
    await utils.waitForQueueFinish(admin.accessToken, 'metadataExtraction', 60_000);
    await utils.waitForQueueFinish(admin.accessToken, 'thumbnailGeneration', 60_000);
  }, 120_000);

  it('makes a video with music and adds it to the library', async () => {
    const { status, body } = await make(
      owner.accessToken,
      photos,
      { title: 'Oslo', loopSamples: String(SAMPLE_RATE) },
      song(2),
    );
    expect(status).toBe(202);
    expect(body).toMatchObject({ title: 'Oslo', status: 'making', assetId: null });

    const film = await finished(body.id);
    expect(film).toMatchObject({ status: 'ready', assetId: expect.any(String) });
    const { body: asset } = await request(app)
      .get(`/assets/${film.assetId}`)
      .set('Authorization', `Bearer ${owner.accessToken}`);
    expect(asset).toMatchObject({ type: 'VIDEO', originalFileName: 'Oslo.mp4', ownerId: owner.userId });

    const { body: video } = await request(app)
      .get(`/assets/${film.assetId}/original`)
      .set('Authorization', `Bearer ${owner.accessToken}`)
      .buffer(true);
    expect(video.subarray(4, 8).toString('latin1')).toBe('ftyp');
    expect(video.includes('mp4a')).toBe(true);
    madeOfPhotos = film.assetId!;
  }, 120_000);

  // The film from the test before is a video like any other: three seconds, with sound.
  it('shows part of a video, with its sound', async () => {
    const { status, body } = await make(owner.accessToken, [photos[0], madeOfPhotos, photos[1]], {
      clips: JSON.stringify([{ assetId: madeOfPhotos, start: 0.5, holds: 2 }]),
      clipSound: 'true',
    });
    expect(status).toBe(202);
    const film = await finished(body.id);
    expect(film).toMatchObject({ status: 'ready' });

    await utils.waitForQueueFinish(admin.accessToken, 'metadataExtraction', 60_000);
    const { body: asset } = await request(app)
      .get(`/assets/${film.assetId}`)
      .set('Authorization', `Bearer ${owner.accessToken}`);
    // One second, two of the video, and one more.
    expect(asset).toMatchObject({ type: 'VIDEO', duration: 4000 });
    const { body: video } = await request(app)
      .get(`/assets/${film.assetId}/original`)
      .set('Authorization', `Bearer ${owner.accessToken}`)
      .buffer(true);
    // There was no music, so the sound is that of the video.
    expect(video.includes('mp4a')).toBe(true);
  }, 120_000);

  it('makes a silent one', async () => {
    const { body } = await make(owner.accessToken, photos);
    await expect(finished(body.id)).resolves.toMatchObject({ status: 'ready' });
  }, 120_000);

  it('does not open a playlist that is sent as music', async () => {
    const playlist = Buffer.from('#EXTM3U\n#EXT-X-TARGETDURATION:9\n#EXTINF:9,\nfile:///etc/passwd\n#EXT-X-ENDLIST\n');
    const { status, body } = await make(owner.accessToken, photos, {}, playlist);
    expect(status).toBe(202);
    await expect(finished(body.id)).resolves.toMatchObject({ status: 'failed', assetId: null });
  }, 120_000);

  it("refuses somebody else's photos", async () => {
    const { status, body } = await make(other.accessToken, photos);
    expect(status).toBe(400);
    expect(body).toEqual(errorDto.badRequest('Not found or no asset.download access'));
    await expect(films(other.accessToken)).resolves.toEqual([]);
  });

  it('refuses two photos', async () => {
    const { status } = await make(owner.accessToken, photos.slice(0, 2));
    expect(status).toBe(400);
  });
});
