import request from 'supertest';
import { SearchController } from 'src/controllers/search.controller.js';
import { AssetType } from 'src/enum.js';
import { SearchService } from 'src/services/search.service.js';
import { errorDto } from 'test/medium/responses.js';
import { ControllerContext, controllerSetup, mockBaseService } from 'test/utils.js';

describe(SearchController.name, () => {
  let ctx: ControllerContext;
  const service = mockBaseService(SearchService);

  beforeAll(async () => {
    ctx = await controllerSetup(SearchController, [{ provide: SearchService, useValue: service }]);
    return () => ctx.close();
  });

  beforeEach(() => {
    service.resetAllMocks();
    ctx.reset();
  });

  describe('POST /search/metadata', () => {
    it('should reject page as a string', async () => {
      const { status, body } = await request(ctx.getHttpServer()).post('/search/metadata').send({ page: 'abc' });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([{ path: ['page'], message: 'Invalid input: expected number, received string' }]),
      );
    });

    it('should reject page as a negative number', async () => {
      const { status, body } = await request(ctx.getHttpServer()).post('/search/metadata').send({ page: -10 });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([{ path: ['page'], message: 'Too small: expected number to be >=1' }]),
      );
    });

    it('should reject page as 0', async () => {
      const { status, body } = await request(ctx.getHttpServer()).post('/search/metadata').send({ page: 0 });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([{ path: ['page'], message: 'Too small: expected number to be >=1' }]),
      );
    });

    it('should reject size as a string', async () => {
      const { status, body } = await request(ctx.getHttpServer()).post('/search/metadata').send({ size: 'abc' });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([{ path: ['size'], message: 'Invalid input: expected number, received string' }]),
      );
    });

    it('should reject an invalid size', async () => {
      const { status, body } = await request(ctx.getHttpServer()).post('/search/metadata').send({ size: -1 });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([{ path: ['size'], message: 'Too small: expected number to be >=1' }]),
      );
    });

    it('should reject an visibility as not an enum', async () => {
      const { status, body } = await request(ctx.getHttpServer())
        .post('/search/metadata')
        .send({ visibility: 'immich' });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([
          { path: ['visibility'], message: expect.stringContaining('Invalid option: expected one of') },
        ]),
      );
    });

    it('should reject an isFavorite as not a boolean', async () => {
      const { status, body } = await request(ctx.getHttpServer())
        .post('/search/metadata')
        .send({ isFavorite: 'immich' });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([
          { path: ['isFavorite'], message: 'Invalid input: expected boolean, received string' },
        ]),
      );
    });

    it('should reject an isEncoded as not a boolean', async () => {
      const { status, body } = await request(ctx.getHttpServer())
        .post('/search/metadata')
        .send({ isEncoded: 'immich' });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([
          { path: ['isEncoded'], message: 'Invalid input: expected boolean, received string' },
        ]),
      );
    });

    it('should reject an isOffline as not a boolean', async () => {
      const { status, body } = await request(ctx.getHttpServer())
        .post('/search/metadata')
        .send({ isOffline: 'immich' });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([
          { path: ['isOffline'], message: 'Invalid input: expected boolean, received string' },
        ]),
      );
    });

    it('should reject an isMotion as not a boolean', async () => {
      const { status, body } = await request(ctx.getHttpServer()).post('/search/metadata').send({ isMotion: 'immich' });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([{ path: ['isMotion'], message: 'Invalid input: expected boolean, received string' }]),
      );
    });

    it('should reject a deprecated field combined with a new structure field', async () => {
      const { status, body } = await request(ctx.getHttpServer())
        .post('/search/metadata')
        .send({ filter: {}, city: 'Oslo' });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([{ path: ['city'], message: 'Deprecated field city cannot be combined with filter' }]),
      );
    });

    it('should reject an unknown key in the filter', async () => {
      const { status, body } = await request(ctx.getHttpServer())
        .post('/search/metadata')
        .send({ filter: { previewPath: { eq: 'preview.webp' } } });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([{ path: ['filter'], message: 'Unrecognized key: "previewPath"' }]),
      );
    });

    it('should reject a nested or', async () => {
      const { status, body } = await request(ctx.getHttpServer())
        .post('/search/metadata')
        .send({ filter: { or: [{ or: [{ city: { eq: 'Oslo' } }] }] } });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([{ path: ['filter', 'or', '0'], message: 'Unrecognized key: "or"' }]),
      );
    });

    it('should reject an empty or branch', async () => {
      const { status, body } = await request(ctx.getHttpServer())
        .post('/search/metadata')
        .send({ filter: { or: [{}] } });
      expect(status).toBe(400);
      expect(body).toEqual(
        errorDto.validationError([
          { path: ['filter', 'or', '0'], message: 'At least one filter condition is required' },
        ]),
      );
    });

    describe('POST /search/random', () => {
      it('should reject if withStacked is not a boolean', async () => {
        const { status, body } = await request(ctx.getHttpServer())
          .post('/search/random')
          .send({ withStacked: 'immich' });
        expect(status).toBe(400);
        expect(body).toEqual(
          errorDto.validationError([
            { path: ['withStacked'], message: 'Invalid input: expected boolean, received string' },
          ]),
        );
      });

      it('should reject if withPeople is not a boolean', async () => {
        const { status, body } = await request(ctx.getHttpServer())
          .post('/search/random')
          .send({ withPeople: 'immich' });
        expect(status).toBe(400);
        expect(body).toEqual(
          errorDto.validationError([
            { path: ['withPeople'], message: 'Invalid input: expected boolean, received string' },
          ]),
        );
      });
    });

    describe('POST /search/person', () => {
      it('should require a name', async () => {
        const { status, body } = await request(ctx.getHttpServer()).get('/search/person').send({});
        expect(status).toBe(400);
        expect(body).toEqual(
          errorDto.validationError([{ path: ['name'], message: 'Invalid input: expected string, received undefined' }]),
        );
      });
    });

    describe('GET /search/places', () => {
      it('should require a name', async () => {
        const { status, body } = await request(ctx.getHttpServer()).get('/search/places').send({});
        expect(status).toBe(400);
        expect(body).toEqual(
          errorDto.validationError([{ path: ['name'], message: 'Invalid input: expected string, received undefined' }]),
        );
      });
    });

    describe('GET /search/suggestions', () => {
      it('should require a type', async () => {
        const { status, body } = await request(ctx.getHttpServer()).get('/search/suggestions').send({});
        expect(status).toBe(400);
        expect(body).toEqual(
          errorDto.validationError([
            { path: ['type'], message: expect.stringContaining('Invalid option: expected one of') },
          ]),
        );
      });

      it('accepts a valid albumId query param', async () => {
        const albumId = '11111111-1111-4111-8111-111111111111';
        ctx.authenticate.mockResolvedValue({});
        service.getSearchSuggestions.mockResolvedValue(['Germany']);

        const { status, body } = await request(ctx.getHttpServer())
          .get('/search/suggestions')
          .query({ type: 'country', albumId });

        expect(status).toBe(200);
        expect(body).toEqual(['Germany']);
        expect(service.getSearchSuggestions).toHaveBeenCalledWith(
          expect.anything(),
          expect.objectContaining({ type: 'country', albumId }),
        );
      });

      it('rejects an invalid albumId query param', async () => {
        const { status, body } = await request(ctx.getHttpServer())
          .get('/search/suggestions')
          .query({ type: 'country', albumId: 'not-a-uuid' });

        expect(status).toBe(400);
        expect(body).toEqual(errorDto.validationError([{ path: ['albumId'], message: 'Invalid UUID' }]));
      });

      it('rejects albumId mixed with withSharedSpaces', async () => {
        const albumId = '11111111-1111-4111-8111-111111111111';

        const { status, body } = await request(ctx.getHttpServer())
          .get('/search/suggestions')
          .query({ type: 'country', albumId, withSharedSpaces: true });

        expect(status).toBe(400);
        expect(body).toEqual(
          errorDto.validationError([{ path: [], message: 'albumId cannot exist alongside withSharedSpaces' }]),
        );
      });

      it('rejects albumId mixed with spaceId', async () => {
        const albumId = '11111111-1111-4111-8111-111111111111';
        const spaceId = '22222222-2222-4222-8222-222222222222';

        const { status, body } = await request(ctx.getHttpServer())
          .get('/search/suggestions')
          .query({ type: 'country', albumId, spaceId });

        expect(status).toBe(400);
        expect(body).toEqual(
          errorDto.validationError([{ path: [], message: 'albumId cannot exist alongside spaceId' }]),
        );
      });

      it('accepts personIds for scoped city suggestions', async () => {
        const personId = '33333333-3333-4333-8333-333333333333';
        ctx.authenticate.mockResolvedValue({});
        service.getSearchSuggestions.mockResolvedValue(['Berlin']);

        const { status, body } = await request(ctx.getHttpServer())
          .get('/search/suggestions')
          .query({ type: 'city', country: 'Germany', personIds: personId });

        expect(status).toBe(200);
        expect(body).toEqual(['Berlin']);
        expect(service.getSearchSuggestions).toHaveBeenCalledWith(
          expect.anything(),
          expect.objectContaining({
            type: 'city',
            country: 'Germany',
            personIds: [personId],
          }),
        );
      });

      it('accepts scoped person tokens for shared-space city suggestions', async () => {
        const personId = '33333333-3333-4333-8333-333333333333';
        ctx.authenticate.mockResolvedValue({});
        service.getSearchSuggestions.mockResolvedValue(['Berlin']);

        const { status, body } = await request(ctx.getHttpServer())
          .get('/search/suggestions')
          .query({
            type: 'city',
            withSharedSpaces: true,
            personIds: `person:${personId}`,
          });

        expect(status).toBe(200);
        expect(body).toEqual(['Berlin']);
        expect(service.getSearchSuggestions).toHaveBeenCalledWith(
          expect.anything(),
          expect.objectContaining({
            type: 'city',
            withSharedSpaces: true,
            personIds: [`person:${personId}`],
          }),
        );
      });

      it('rejects malformed scoped person tokens for search suggestions', async () => {
        const { status, body } = await request(ctx.getHttpServer()).get('/search/suggestions').query({
          type: 'city',
          withSharedSpaces: true,
          personIds: 'bad:token',
        });

        expect(status).toBe(400);
        expect(body).toEqual(
          errorDto.validationError([
            { path: ['personIds', '0'], message: expect.stringContaining('must match pattern') },
          ]),
        );
      });

      it('accepts city and mediaType query params (#858)', async () => {
        ctx.authenticate.mockResolvedValue({});
        service.getSearchSuggestions.mockResolvedValue(['Canon EOS R5']);

        const { status } = await request(ctx.getHttpServer()).get('/search/suggestions').query({
          type: 'camera-model',
          make: 'Canon',
          city: 'Berlin',
          mediaType: 'IMAGE',
        });

        expect(status).toBe(200);
        expect(service.getSearchSuggestions).toHaveBeenCalledWith(
          expect.anything(),
          expect.objectContaining({ city: 'Berlin', mediaType: AssetType.Image }),
        );
      });

      // The filter panel spreads its whole FilterContext into this request. An undeclared param is
      // stripped by the validation pipe with a 200, so the only way to notice is to assert on what
      // the service actually receives.
      it('forwards the state, lens and contributor narrowings to the service', async () => {
        const ownerId = '44444444-4444-4444-8444-444444444444';
        ctx.authenticate.mockResolvedValue({});
        service.getSearchSuggestions.mockResolvedValue(['Canon EOS R5']);

        const { status } = await request(ctx.getHttpServer()).get('/search/suggestions').query({
          type: 'camera-model',
          make: 'Canon',
          state: 'Bavaria',
          lensModel: 'RF24-105mm F4 L IS USM',
          ownerId,
        });

        expect(status).toBe(200);
        expect(service.getSearchSuggestions).toHaveBeenCalledWith(
          expect.anything(),
          expect.objectContaining({ state: 'Bavaria', lensModel: 'RF24-105mm F4 L IS USM', ownerId }),
        );
      });

      it('rejects a non-uuid contributor narrowing', async () => {
        const { status, body } = await request(ctx.getHttpServer())
          .get('/search/suggestions')
          .query({ type: 'camera-model', ownerId: 'not-a-uuid' });

        expect(status).toBe(400);
        expect(body).toEqual(errorDto.validationError([{ path: ['ownerId'], message: 'Invalid UUID' }]));
      });

      it('rejects an invalid mediaType (#858)', async () => {
        const { status, body } = await request(ctx.getHttpServer()).get('/search/suggestions').query({
          type: 'camera-model',
          mediaType: 'bogus',
        });

        expect(status).toBe(400);
        expect(body).toEqual(
          errorDto.validationError([
            { path: ['mediaType'], message: expect.stringContaining('Invalid option: expected one of') },
          ]),
        );
      });
    });
  });
});
