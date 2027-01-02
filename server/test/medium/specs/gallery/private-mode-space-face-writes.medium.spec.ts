/**
Private mode on a Space editor's face writes (specs/2026-12-27-private-mode-design.md, "A photo the caller cannot see
is a photo that is not there"). A face on another member's private photo is a face the editor cannot see, so every
write that takes a face id answers it as a face that is not in the Space, as it does a face on a Locked photo
(`reviewableAssetVisibility`), and changes nothing. The photo's owner (the Space's owner) with an unlocked session
sees the photo and may act on its faces.

| Write by face id                           | Editor, face on a private photo     | Its owner, unlocked (control) |
| ------------------------------------------ | ----------------------------------- | ----------------------------- |
| New Space person from the face             | "Face not found", nothing created   | created                       |
| Attach the face to a Space person          | "Face not found", not attached      | attached                      |
| Detach the face from a Space person        | "Face not found", stays attached    | detached                      |
| Delete an editor-drawn face                | "Face not found", the face stays    | deleted                       |
| Reject a suggested face                    | no-op, no verdict written           | written                       |
| Make it a Space person's face (person edit) | "must belong to an asset in the Space", unchanged | changed       |

The same calls on an ordinary photo's face succeed for the editor (each test checks it first).

Mutation-checked: with the check taken out of `isFaceAssignableInSpace`, the first three rows fail; out of
`isFaceReachableInSpace`, the delete and reject rows; out of `updateSpacePerson`, the person edit row.
*/
import { BadRequestException } from '@nestjs/common';
import { Kysely } from 'kysely';
import { SharedSpaceRole, SourceType } from 'src/enum.js';
import { FaceSearchRepository } from 'src/gallery/repositories/face-search.repository.js';
import { QueueMaintenanceRepository } from 'src/gallery/repositories/queue-maintenance.repository.js';
import { AccessRepository } from 'src/repositories/access.repository.js';
import { ConfigRepository } from 'src/repositories/config.repository.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { SystemMetadataRepository } from 'src/repositories/system-metadata.repository.js';
import { DB } from 'src/schema/index.js';
import { SharedSpaceService } from 'src/services/shared-space.service.js';
import { insertPrivate, sessionAuth } from 'test/gallery/private-mode.js';
import { newMediumService } from 'test/medium.factory.js';
import { getKyselyDB } from 'test/utils.js';

let database: Kysely<DB>;

beforeAll(async () => {
  database = await getKyselyDB();
});

const setup = () => {
  const { sut, ctx } = newMediumService(SharedSpaceService, {
    database,
    real: [
      AccessRepository,
      ConfigRepository,
      DatabaseRepository,
      FaceIdentityRepository,
      FacePersonVerdictRepository,
      FaceSearchRepository,
      PersonRepository,
      SharedSpaceRepository,
      SystemMetadataRepository,
    ],
    mock: [JobRepository, LoggingRepository, QueueMaintenanceRepository],
  });
  ctx.getMock(JobRepository).queue.mockResolvedValue();
  ctx.getMock(JobRepository).queueAll.mockResolvedValue();
  ctx.getMock(QueueMaintenanceRepository).hasInFlightDedupChain.mockResolvedValue(false);
  return { sut, ctx };
};

/**
A Space whose member shared an ordinary photo and a private one, each with a detected face; an editor; an empty Space
person; and a face on each photo the editor drew by hand.
*/
const world = async () => {
  const { sut, ctx } = setup();
  const { user: member } = await ctx.newUser();
  const { user: editor } = await ctx.newUser();
  const { space } = await ctx.newSharedSpace({ createdById: member.id, faceRecognitionEnabled: true });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: member.id, role: SharedSpaceRole.Owner });
  await ctx.newSharedSpaceMember({ spaceId: space.id, userId: editor.id, role: SharedSpaceRole.Editor });

  const photoWithFace = async () => {
    const { asset } = await ctx.newAsset({ ownerId: member.id });
    const { assetFace } = await ctx.newAssetFace({ assetId: asset.id, sourceType: SourceType.MachineLearning });
    await ctx.newSharedSpaceAsset({ spaceId: space.id, assetId: asset.id, addedById: member.id });
    return { assetId: asset.id, faceId: assetFace.id };
  };
  const open = await photoWithFace();
  const secret = await photoWithFace();
  const drawnOn = async (assetId: string) => {
    const { assetFace } = await ctx.newAssetFace({ assetId, sourceType: SourceType.Manual, createdBy: editor.id });
    return assetFace.id;
  };
  const { id: personId } = await database
    .insertInto('shared_space_person')
    .values({ spaceId: space.id, name: 'Somebody', type: 'person' })
    .returning('id')
    .executeTakeFirstOrThrow();
  await insertPrivate(database, secret.assetId);

  return {
    sut,
    spaceId: space.id,
    personId,
    open,
    secret,
    openDrawnFaceId: await drawnOn(open.assetId),
    drawnFaceId: await drawnOn(secret.assetId),
    editor: await sessionAuth(ctx, editor.id),
    owner: await sessionAuth(ctx, member.id, { unlocked: true }),
  };
};

const notFound = new BadRequestException('Face not found');

const facesOf = async (personId: string) => {
  const rows = await database
    .selectFrom('shared_space_person_face')
    .select('assetFaceId')
    .where('personId', '=', personId)
    .execute();
  return rows.map(({ assetFaceId }) => assetFaceId);
};

const spacePeopleHolding = async (assetFaceId: string) => {
  const rows = await database
    .selectFrom('shared_space_person_face')
    .select('personId')
    .where('assetFaceId', '=', assetFaceId)
    .execute();
  return rows.length;
};

const faceExists = async (id: string) =>
  !!(await database.selectFrom('asset_face').select('id').where('id', '=', id).executeTakeFirst());

const verdictsOn = (assetFaceId: string) =>
  database.selectFrom('face_person_verdict').select('status').where('assetFaceId', '=', assetFaceId).execute();

describe("a Space editor's face writes", () => {
  it('make no Space person from a face on a private photo', async () => {
    const { sut, spaceId, open, secret, editor, owner } = await world();

    await expect(sut.createSpacePerson(editor, spaceId, { assetFaceId: secret.faceId })).rejects.toThrow(notFound);
    await expect(spacePeopleHolding(secret.faceId)).resolves.toBe(0);

    await sut.createSpacePerson(editor, spaceId, { assetFaceId: open.faceId });
    await expect(spacePeopleHolding(open.faceId)).resolves.toBe(1);
    await sut.createSpacePerson(owner, spaceId, { assetFaceId: secret.faceId });
    await expect(spacePeopleHolding(secret.faceId)).resolves.toBe(1);
  });

  it('do not attach a face on a private photo', async () => {
    const { sut, spaceId, personId, open, secret, editor, owner } = await world();
    await sut.attachFaceToSpacePerson(editor, spaceId, personId, open.faceId);

    await expect(sut.attachFaceToSpacePerson(editor, spaceId, personId, secret.faceId)).rejects.toThrow(notFound);
    await expect(facesOf(personId)).resolves.toEqual([open.faceId]);

    await sut.attachFaceToSpacePerson(owner, spaceId, personId, secret.faceId);
    await expect(facesOf(personId).then((ids) => ids.toSorted())).resolves.toEqual(
      [open.faceId, secret.faceId].toSorted(),
    );
  });

  it('do not detach a face on a private photo', async () => {
    const { sut, spaceId, personId, open, secret, editor, owner } = await world();
    await database
      .insertInto('shared_space_person_face')
      .values([open.faceId, secret.faceId].map((assetFaceId) => ({ personId, assetFaceId })))
      .execute();
    await sut.detachFaceFromSpacePerson(editor, spaceId, personId, open.faceId);

    await expect(sut.detachFaceFromSpacePerson(editor, spaceId, personId, secret.faceId)).rejects.toThrow(notFound);
    await expect(facesOf(personId)).resolves.toEqual([secret.faceId]);

    await sut.detachFaceFromSpacePerson(owner, spaceId, personId, secret.faceId);
    await expect(facesOf(personId)).resolves.toEqual([]);
  });

  it('do not delete a face they drew on a photo since marked private', async () => {
    const { sut, spaceId, openDrawnFaceId, drawnFaceId, editor, owner } = await world();
    await sut.deleteSpaceAssetFace(editor, spaceId, openDrawnFaceId);
    await expect(faceExists(openDrawnFaceId)).resolves.toBe(false);

    await expect(sut.deleteSpaceAssetFace(editor, spaceId, drawnFaceId)).rejects.toThrow(notFound);
    await expect(faceExists(drawnFaceId)).resolves.toBe(true);

    await sut.deleteSpaceAssetFace(owner, spaceId, drawnFaceId);
    await expect(faceExists(drawnFaceId)).resolves.toBe(false);
  });

  it('write no verdict on a face on a private photo', async () => {
    const { sut, spaceId, personId, open, secret, editor, owner } = await world();
    await expect(sut.rejectSpacePersonFaceSuggestion(editor, spaceId, personId, open.faceId)).resolves.toBe(true);
    await expect(verdictsOn(open.faceId)).resolves.toEqual([{ status: 'rejected' }]);

    await expect(sut.rejectSpacePersonFaceSuggestion(editor, spaceId, personId, secret.faceId)).resolves.toBe(false);
    await expect(verdictsOn(secret.faceId)).resolves.toEqual([]);

    await expect(sut.rejectSpacePersonFaceSuggestion(owner, spaceId, personId, secret.faceId)).resolves.toBe(true);
    await expect(verdictsOn(secret.faceId)).resolves.toEqual([{ status: 'rejected' }]);
  });

  it("do not make a face on a private photo a Space person's face through the person edit", async () => {
    const { sut, spaceId, personId, open, secret, editor, owner } = await world();
    const representative = async () => {
      const row = await database
        .selectFrom('shared_space_person')
        .select('representativeFaceId')
        .where('id', '=', personId)
        .executeTakeFirstOrThrow();
      return row.representativeFaceId;
    };

    await expect(
      sut.updateSpacePerson(editor, spaceId, personId, { representativeFaceId: secret.faceId }),
    ).rejects.toThrow(new BadRequestException('Representative face must belong to an asset in the space'));
    await expect(representative()).resolves.toBeNull();

    await sut.updateSpacePerson(editor, spaceId, personId, { representativeFaceId: open.faceId });
    await expect(representative()).resolves.toBe(open.faceId);
    await sut.updateSpacePerson(owner, spaceId, personId, { representativeFaceId: secret.faceId });
    await expect(representative()).resolves.toBe(secret.faceId);
  });
});
