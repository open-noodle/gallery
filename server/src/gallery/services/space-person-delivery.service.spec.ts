import { JobName, JobStatus } from 'src/enum.js';
import { SpacePersonDeliveryService } from 'src/gallery/services/space-person-delivery.service.js';
import { PersonService } from 'src/services/person.service.js';
import { AssetFaceFactory } from 'test/factories/asset-face.factory.js';
import { AssetFactory } from 'test/factories/asset.factory.js';
import { PersonFactory } from 'test/factories/person.factory.js';
import { getForFaceSearch, getForFacialRecognitionJob } from 'test/mappers.js';
import { newTestService } from 'test/utils.js';

describe(SpacePersonDeliveryService.name, () => {
  beforeEach(() => {
    vi.stubEnv('GALLERY_SPACE_PERSON_AUTO_ADD', 'true');
  });

  afterEach(() => {
    vi.unstubAllEnvs();
  });

  it('does not replace a newer assignment or identity when recognition loses the race', async () => {
    const { sut, mocks } = newTestService(PersonService);
    const asset = AssetFactory.create();
    const face = AssetFaceFactory.create({ assetId: asset.id });
    const person = PersonFactory.create({ ownerId: asset.ownerId });
    const match = AssetFaceFactory.create({ personGroupId: person.personGroupId });
    mocks.systemMetadata.get.mockResolvedValue({ machineLearning: { facialRecognition: { minFaces: 1 } } });
    mocks.person.getFaceForFacialRecognitionJob.mockResolvedValue(getForFacialRecognitionJob(face, asset));
    mocks.search.searchFaces.mockResolvedValue([getForFaceSearch(match, 0)]);
    mocks.person.getByGroupId.mockResolvedValue(person);
    mocks.spacePersonDelivery.assign.mockResolvedValue(undefined);

    await expect(sut.handleRecognizeFaces({ id: face.id, deferred: true, skipSharedSpaceMatch: true })).resolves.toBe(
      JobStatus.Skipped,
    );
    expect(mocks.spacePersonDelivery.assign).toHaveBeenCalledWith({
      id: face.id,
      updateId: face.updateId,
      ownerId: asset.ownerId,
      personGroupId: person.personGroupId,
    });
    expect(mocks.person.reassignFaces).not.toHaveBeenCalled();
    expect(mocks.faceIdentity.replaceFaceIdentity).not.toHaveBeenCalled();
  });

  it('keeps the leased event recoverable if Redis fails after commit', async () => {
    const { sut, mocks } = newTestService(SpacePersonDeliveryService);
    mocks.cron.create.mockReturnValue(undefined);
    mocks.spacePersonDelivery.claim.mockResolvedValue([{ id: 'event', attempts: 1 }]);
    mocks.job.queueAll.mockRejectedValue(new Error('Redis unavailable'));
    await sut.onBootstrap();
    expect(mocks.cron.create).toHaveBeenCalled();
    expect(mocks.job.queueAll).toHaveBeenCalledWith([{ name: JobName.SpacePersonDelivery, data: { id: 'event' } }]);
    expect(mocks.logger.error).toHaveBeenCalled();
    expect(mocks.spacePersonDelivery.finish).not.toHaveBeenCalled();
  });

  it('only acknowledges a downstream match after enqueue succeeds', async () => {
    const { sut, mocks } = newTestService(SpacePersonDeliveryService);
    const data = { assetId: 'photo', spaceId: 'space' };
    mocks.spacePersonDelivery.get.mockResolvedValue({ ...data, kind: 'matchSpace', currentLink: 'link' });
    mocks.job.queue.mockRejectedValueOnce(new Error('Redis unavailable')).mockResolvedValueOnce(undefined);
    await expect(sut.handleDelivery({ id: 'event' })).rejects.toThrow('Redis unavailable');
    expect(mocks.spacePersonDelivery.finish).not.toHaveBeenCalled();
    await expect(sut.handleDelivery({ id: 'event' })).resolves.toBe(JobStatus.Success);
    expect(mocks.job.queue).toHaveBeenCalledWith({ name: JobName.SharedSpaceFaceMatch, data });
    expect(mocks.spacePersonDelivery.finish).toHaveBeenCalledWith('event');
  });

  it('skips removed or replaced direct links and consumed retries', async () => {
    const { sut, mocks } = newTestService(SpacePersonDeliveryService);
    mocks.spacePersonDelivery.get
      .mockResolvedValueOnce({ assetId: 'photo', spaceId: 'space', kind: 'matchSpace', currentLink: null })
      .mockResolvedValueOnce(undefined);
    await expect(sut.handleDelivery({ id: 'event' })).resolves.toBe(JobStatus.Skipped);
    await expect(sut.handleDelivery({ id: 'event' })).resolves.toBe(JobStatus.Skipped);
    expect(mocks.job.queue).not.toHaveBeenCalled();
    expect(mocks.spacePersonDelivery.finish).toHaveBeenCalledTimes(1);
  });
});
