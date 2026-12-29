import { Transaction } from 'kysely';
import { chunk } from 'lodash-es';
import { JOBS_ASSET_PAGINATION_SIZE } from 'src/constants.js';
import { JobName } from 'src/enum.js';
import { DatabaseRepository } from 'src/repositories/database.repository.js';
import { FaceIdentityRepository } from 'src/repositories/face-identity.repository.js';
import { FacePersonVerdictRepository } from 'src/repositories/face-person-verdict.repository.js';
import { FaceRepairDeclineRepository } from 'src/repositories/face-repair-decline.repository.js';
import { FaceRepairRepository } from 'src/repositories/face-repair.repository.js';
import { JobRepository } from 'src/repositories/job.repository.js';
import { LoggingRepository } from 'src/repositories/logging.repository.js';
import { PersonRepository } from 'src/repositories/person.repository.js';
import { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';
import { DB } from 'src/schema/index.js';
import { VerdictMaps, VerdictTarget, isSettledForOwner, targetTokens } from 'src/utils/face-repair.js';

export interface FaceAssignmentServiceDependencies {
  databaseRepository: DatabaseRepository;
  faceIdentityRepository: FaceIdentityRepository;
  facePersonVerdictRepository: FacePersonVerdictRepository;
  faceRepairDeclineRepository: FaceRepairDeclineRepository;
  faceRepairRepository: FaceRepairRepository;
  jobRepository: JobRepository;
  logger: LoggingRepository;
  personRepository: PersonRepository;
  sharedSpaceRepository: SharedSpaceRepository;
}

// Someone correcting several faces of one photo sends one request per face. BullMQ drops a job whose id is still
// running, so a match started by the first save could miss the next one; waiting lets one match read them all.
const SPACE_FACE_MATCH_DELAY_MS = 5000;

export interface AssignFacesInput {
  personGroupId: string;
  faceIds: string[];
  // `manual` is a human placement: the durable lock no scan questions. `owner-person` is an ordinary one.
  strength: 'manual' | 'owner-person';
  // Omitted: move the faces unconditionally (a user's explicit reassignment).
  // A different person: move only the faces still on `from` that are ML-sourced, visible and not deleted
  // (reattributeFaces), the cleanup engine's write-time guard against a concurrent move since it planned.
  // `personGroupId` itself: move nothing, re-affirm the faces where they sit; the only filter is that they are
  // still on the person (unless `movableOnly`).
  from?: string;
  // With `from` equal to `personGroupId`, still apply the move's filter (ML-sourced, visible, not deleted). The
  // cleanup engine routes current → suspected owner and the two can coincide; a re-affirm there must not touch a
  // hand-drawn face the move would have skipped (an unlocked route would otherwise downgrade its manual link).
  movableOnly?: boolean;
}

// Plain class (not @Injectable, not a repository), built once in BaseService's constructor and shared as
// `this.faceAssignmentService`, the same cross-service-sharing pattern IdentityMergePropagationService uses.
//
// It owns both sides of "face F belongs to person P": the write (assignFaces, the one placement sequence every
// personal path goes through) and the read (settlement: has a human already decided F for P). Both key on
// the same tables and the same target tokens, so they live together.
export class FaceAssignmentService {
  constructor(private deps: FaceAssignmentServiceDependencies) {}

  // "These faces now belong to this person." The face moves, its identity link is re-pointed at the person
  // with the given strength, every still-pending suggestion for it drains, and any rejected/ignored verdict
  // against THIS person is cleared (the newer human decision wins; a verdict against a different person
  // survives). All of it commits together: a face on the new person still carrying the old identity is the
  // torn state FaceIdentityBackfill resolves back to the old person, silently reverting the move (D14).
  //
  // Joins the caller's transaction when given one (e.g. a suggestion claim that must roll back with it),
  // otherwise opens its own and queues the spaces' face matching once it has committed. A caller with its own
  // transaction calls queueSpaceFaceMatches itself after its commit. Returns the ids actually assigned. Feature
  // photos stay the caller's follow-up: only the caller knows whose representative face it just took away.
  async assignFaces(input: AssignFacesInput, trx?: Transaction<DB>): Promise<string[]> {
    if (input.faceIds.length === 0) {
      return [];
    }
    if (!trx) {
      const assignedIds = await this.deps.databaseRepository.runInTransaction((trx) => this.assignFaces(input, trx));
      await this.queueSpaceFaceMatches(assignedIds);
      return assignedIds;
    }

    const { personGroupId, from, strength } = input;
    let faceIds = input.faceIds;
    // Before the faces move: a merge locks identities first and faces after, and the other order deadlocks with it (#1691).
    const identity = await this.deps.faceIdentityRepository.ensurePersonIdentity(personGroupId, trx);
    if (from === undefined) {
      await this.deps.personRepository.reassignFaces({ faceIds, newPersonGroupId: personGroupId }, trx);
    } else if (from !== personGroupId || input.movableOnly) {
      // In place, reattributeFaces sets the person the faces already carry: a no-op write that returns only the
      // faces the move filter admits.
      faceIds = await this.deps.faceRepairRepository.reattributeFaces(from, personGroupId, faceIds, trx);
      if (faceIds.length === 0) {
        return [];
      }
    }

    // `requirePersonId` re-checks placement inside this transaction, so only a face actually on the person is
    // re-linked, drained and cleared (H5). It is the only guard for the in-place case.
    faceIds = await this.deps.faceIdentityRepository.replaceFaceIdentities(
      { assetFaceIds: faceIds, identityId: identity.id, source: strength, requirePersonId: personGroupId },
      trx,
    );
    await this.deps.facePersonVerdictRepository.drainPendingForFaces(faceIds, trx);
    await this.deps.facePersonVerdictRepository.clearNegativeForTarget(
      { personGroupId, identityId: identity.id },
      faceIds,
      trx,
    );
    return faceIds;
  }

  // The people of a space are a projection: until its face matching reads the photo again, the space keeps showing
  // the person the face was on before (#1227). One job per space and photo, however many faces moved. The faces are
  // already saved by now, so a failure to queue is logged and does not fail the request. `editedIn` is the space an editor
  // made the change in: it already shows it, and a match there could only take it back.
  async queueSpaceFaceMatches(assetFaceIds: string[], { editedIn }: { editedIn?: string } = {}): Promise<void> {
    try {
      const targets = await this.deps.sharedSpaceRepository.getFaceMatchTargets(assetFaceIds);
      const others = targets.filter(({ spaceId }) => spaceId !== editedIn);
      for (const batch of chunk(others, JOBS_ASSET_PAGINATION_SIZE)) {
        await this.deps.jobRepository.queueAll(
          batch.map(({ spaceId, assetId }) => ({
            name: JobName.SharedSpaceFaceMatch as const,
            data: { spaceId, assetId, delay: SPACE_FACE_MATCH_DELAY_MS },
          })),
        );
      }
    } catch (error: Error | any) {
      this.deps.logger.error(`Failed to queue space face matching: ${error}`, error?.stack);
    }
  }

  // Which of these faces a human has already settled for this target: placed anywhere (a manual identity
  // link, owner-agnostic), or said "not this person/identity" about. The same predicate the cleanup engine
  // applies (isSettledForOwner over targetTokens). claimPending's eligibility gate is its SQL twin, pinned
  // equal by test/medium/specs/services/face-assignment.service.spec.ts.
  async getSettledFaceIds(assetFaceIds: string[], target: VerdictTarget): Promise<Set<string>> {
    const unique = [...new Set(assetFaceIds)];
    if (unique.length === 0) {
      return new Set();
    }
    const [manualLinkedFaceIds, negativeFaceTargets] = await Promise.all([
      this.deps.faceIdentityRepository.getManualLinkedFaceIds(unique),
      this.deps.facePersonVerdictRepository.getNegativeVerdictTokens(unique),
    ]);
    // isSettledForOwner keys tokens by suspected owner; here there is exactly one, the target.
    const ownerTokens = new Map([['target', targetTokens(target)]]);
    return new Set(
      unique.filter((assetFaceId) =>
        isSettledForOwner(
          { assetFaceId, suspectedOwnerId: 'target' },
          { manualLinkedFaceIds, negativeFaceTargets, ownerTokens },
        ),
      ),
    );
  }

  // The cleanup engine's exclusion inputs for a bounded set of flagged faces. Every source is scoped to the
  // ids the scan actually produced, never an unscoped table read.
  async buildVerdictMaps(scope: {
    assetFaceIds: string[];
    personIds: string[];
    suspectedOwnerIds: string[];
  }): Promise<VerdictMaps> {
    const uniqueFaceIds = [...new Set(scope.assetFaceIds)];
    const uniqueOwnerIds = [...new Set(scope.suspectedOwnerIds)];

    const [manualLinkedFaceIds, negativeFaceTargets, ownerTokens, mutedPersons] = await Promise.all([
      this.deps.faceIdentityRepository.getManualLinkedFaceIds(uniqueFaceIds),
      this.deps.facePersonVerdictRepository.getNegativeVerdictTokens(uniqueFaceIds),
      this.deps.faceIdentityRepository.getPersonVerdictTokens(uniqueOwnerIds),
      this.deps.faceRepairDeclineRepository.getClusterMuteMap(scope.personIds),
    ]);

    return { manualLinkedFaceIds, negativeFaceTargets, ownerTokens, mutedPersons };
  }
}
