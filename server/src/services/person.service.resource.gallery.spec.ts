import { BadRequestException } from '@nestjs/common';
import { Resource } from 'src/resource-paths.js';
import { PersonService } from 'src/services/person.service.js';
import { AuthFactory } from 'test/factories/auth.factory.js';
import { newUuid } from 'test/small.factory.js';
import { ServiceMocks, expectResourceEvents, newTestService } from 'test/utils.js';

// Gallery's person service sends its resource events to the acting user only (specs/2026-11-30-resource-updates-design.md).
describe('PersonService resource events', () => {
  let sut: PersonService;
  let mocks: ServiceMocks;

  beforeEach(() => {
    ({ sut, mocks } = newTestService(PersonService));
  });

  it('tells only the caller about a deleted person', async () => {
    const auth = AuthFactory.create();
    const id = newUuid();
    mocks.access.galleryPerson.checkOwnerAccess.mockResolvedValue(new Set([id]));
    mocks.person.delete.mockResolvedValue([]);

    await sut.deleteAll(auth, { ids: [id] });

    expectResourceEvents(mocks, {
      userIds: [auth.user.id],
      changed: [Resource.searchPerson()],
      deleted: [Resource.person({ id })],
    });
  });

  it('tells no one when the delete is denied', async () => {
    mocks.access.galleryPerson.checkOwnerAccess.mockResolvedValue(new Set());

    await expect(sut.deleteAll(AuthFactory.create(), { ids: [newUuid()] })).rejects.toBeInstanceOf(BadRequestException);

    expect(mocks.resource.send).not.toHaveBeenCalled();
  });

  it('tells only the caller about a deleted face', async () => {
    const auth = AuthFactory.create();
    const id = newUuid();
    mocks.access.person.checkFaceOwnerAccess.mockResolvedValue(new Set([id]));
    mocks.sharedSpace.getPersonIdsHoldingFaces.mockResolvedValue([]);
    mocks.sharedSpace.recountPersons.mockResolvedValue();

    await sut.deleteFace(auth, id, { force: true });

    expectResourceEvents(mocks, { userIds: [auth.user.id], changed: [Resource.people(), Resource.faces()] });
  });

  it('tells no one when the face delete is denied', async () => {
    mocks.access.person.checkFaceOwnerAccess.mockResolvedValue(new Set());

    await expect(sut.deleteFace(AuthFactory.create(), newUuid(), { force: true })).rejects.toBeInstanceOf(
      BadRequestException,
    );

    expect(mocks.resource.send).not.toHaveBeenCalled();
  });
});
