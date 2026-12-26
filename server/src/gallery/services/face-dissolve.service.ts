import { BadRequestException, ConflictException, Injectable, NotFoundException } from '@nestjs/common';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { DatabaseLock, JobName, QueueName } from 'src/enum.js';
import {
  DissolveListQuery,
  DissolveListResponse,
  DissolveRequest,
  DissolveResponse,
  DissolveWarning,
  PeopleHealthQuery,
} from 'src/gallery/dtos/face-dissolve.dto.js';
import {
  DissolveCounts,
  DissolveRecord,
  DissolveWriteResult,
  PersonHealthRow,
} from 'src/gallery/repositories/face-dissolve.repository.js';
import { BaseService } from 'src/services/base.service.js';
import { isFacialRecognitionEnabled } from 'src/utils/misc.js';

@Injectable()
export class FaceDissolveService extends BaseService {
  /**
  The contamination signal. Deliberately NOT the picker search (searchOwnerPeople) — this aggregate is what
  makes a person with only EXIF faces findable at all, since no scan will ever flag one.
  */
  async getPeopleHealth(
    dto: PeopleHealthQuery,
  ): Promise<{ people: PersonHealthRow[]; total: number; hasMore: boolean }> {
    return this.faceDissolveRepository.getPeopleHealth({
      ownerId: dto.ownerId,
      sort: dto.sort,
      page: dto.page,
      size: dto.size,
    });
  }

  async preview(personId: string, dto: DissolveRequest): Promise<DissolveResponse> {
    const person = await this.requirePerson(personId);
    const counts = await this.faceDissolveRepository.getCounts(personId, dto.scope);
    return {
      personId: person.personGroupId,
      counts,
      expectedFaceCount: counts.faces,
      warnings: await this.buildWarnings(counts),
    };
  }

  async apply(auth: AuthDto, personId: string, dto: DissolveRequest): Promise<DissolveResponse> {
    const person = await this.requirePerson(personId);
    await this.refuseWhileRecognitionRuns();

    // The check above is a snapshot: recognition can start right after it. Every recognition job takes this lock, so
    // none can add a face to the person between the count and the commit.
    const { counts, result } = await this.databaseRepository.withLock(DatabaseLock.FacialRecognition, async () => {
      const counts = await this.faceDissolveRepository.getCounts(personId, dto.scope);
      if (counts.faces !== dto.expectedFaceCount) {
        throw new ConflictException('The faces changed since the preview. Review the preview again.');
      }

      // One transaction: the write, and the pending suggestions of the faces it hid. A hidden face's stale suggestion
      // must clear iff the hide commits, the same pairing the console's "Not a face" detach uses.
      const result: DissolveWriteResult = await this.databaseRepository.runInTransaction(async (trx) => {
        const written = await this.faceDissolveRepository.dissolve(
          {
            personGroupId: personId,
            scope: dto.scope,
            ownerId: person.ownerId,
            personName: person.name,
            actorId: auth.user.id,
          },
          trx,
        );
        await this.facePersonVerdictRepository.drainPendingForFaces(written.hiddenFaceIds, trx);
        // A Space person that lost faces but survives would otherwise keep showing, and sorting by, its old counts.
        await this.sharedSpaceRepository.recountPersons(written.keptSpacePersonIds, trx);
        return written;
      });
      return { counts, result };
    });

    if (result.deletedThumbnailPath) {
      await this.jobRepository.queue({ name: JobName.FileDelete, data: { files: [result.deletedThumbnailPath] } });
    }

    // A surviving person must never keep a hidden or deleted face as its thumbnail.
    if (!result.personRemoved) {
      const repointed = await this.faceRepairRepository.reconcileRepresentativeFaces([personId]);
      if (repointed.length > 0) {
        await this.jobRepository.queueAll(
          repointed.map(({ ownerId, personGroupId }) => ({
            name: JobName.PersonGenerateThumbnail as const,
            data: { ownerId, personGroupId },
          })),
        );
      }
    }

    // The repair for deleted imported faces. Detected faces are hidden and never re-scanned. NOT PersonCleanup (L2),
    // NOT deleteUnreferencedIdentities (L5), NOT deleteAllOrphanedPersons (L1): all three are unscoped.
    if (result.assetsCleared > 0) {
      await this.jobRepository.queue({ name: JobName.AssetDetectFacesQueueAll, data: { force: false } });
    }

    this.logger.log(
      `Dissolved person ${personId} (${person.name}), scope=${dto.scope}: ${result.hiddenFaceIds.length} hidden, ` +
        `${result.deleted} deleted, ${result.unassigned} unassigned, ${result.assetsCleared} photos re-queued, ` +
        `person ${result.personRemoved ? 'removed' : 'kept'}`,
    );

    return {
      personId,
      counts,
      expectedFaceCount: counts.faces,
      warnings: await this.buildWarnings(counts),
      ...(result.dissolveId && { dissolveId: result.dissolveId }),
    };
  }

  async listDissolves(dto: DissolveListQuery): Promise<DissolveListResponse> {
    const { items, hasMore } = await this.faceDissolveRepository.listDissolves({ page: dto.page, size: dto.size });
    return {
      items: items.map((item: DissolveRecord) => ({
        ...item,
        createdAt: item.createdAt.toISOString(),
        restoredAt: item.restoredAt?.toISOString() ?? null,
      })),
      hasMore,
    };
  }

  /**
  Brings a dissolve's hidden faces back as unnamed faces. Recognition then sorts them again, and will most likely
  group them the way it did before: the Dissolved page says so before the admin confirms.
  */
  async restore(dissolveId: string): Promise<{ restored: number; skipped: number }> {
    const record = await this.faceDissolveRepository.getDissolve(dissolveId);
    if (!record) {
      throw new NotFoundException('Dissolve not found');
    }
    if (record.restoredAt) {
      throw new ConflictException('This dissolve was already restored');
    }
    await this.refuseWhileRecognitionRuns();

    const result = await this.databaseRepository.withLock(DatabaseLock.FacialRecognition, () =>
      this.databaseRepository.runInTransaction((trx) => this.faceDissolveRepository.restore(dissolveId, trx)),
    );
    if (!result) {
      throw new NotFoundException('Dissolve not found');
    }
    if (result === 'already-restored') {
      throw new ConflictException('This dissolve was already restored');
    }

    // NOT PersonCleanup or any other unscoped job: the non-forced pass only picks up unassigned faces.
    if (result.restored > 0) {
      await this.jobRepository.queue({ name: JobName.FacialRecognitionQueueAll, data: { force: false } });
    }
    this.logger.log(`Restored dissolve ${dissolveId}: ${result.restored} faces back, ${result.skipped} skipped`);
    return result;
  }

  private async requirePerson(personId: string) {
    const person = await this.personRepository.getByGroupIdOnly(personId);
    if (!person) {
      throw new NotFoundException('Person not found');
    }
    // Pet re-detection is a separate pipeline (L6).
    if (person.type === 'pet') {
      throw new BadRequestException('Pets cannot be dissolved');
    }
    return person;
  }

  /** A dissolve or restore under a running recognition or detection pass would race it (L13). */
  protected async refuseWhileRecognitionRuns() {
    for (const queue of [QueueName.FacialRecognition, QueueName.FaceDetection]) {
      if (await this.jobRepository.isActive(queue)) {
        throw new ConflictException('Refusing while face detection or recognition is running');
      }
    }
  }

  private async buildWarnings(counts: DissolveCounts): Promise<DissolveWarning[]> {
    const warnings: DissolveWarning[] = [];

    if (counts.keep > 0) {
      warnings.push({ code: 'hand-drawn-kept', count: counts.keep });
    }
    if (counts.notRedetectable > 0) {
      warnings.push({ code: 'not-redetectable', count: counts.notRedetectable });
    }
    if (counts.sharedAssets > 0) {
      warnings.push({ code: 'shared-assets', count: counts.sharedAssets });
    }
    if (counts.spacePersonsKept > 0) {
      warnings.push({ code: 'space-persons-kept', count: counts.spacePersonsKept });
    }
    // Imported faces prove the setting was on when the files were imported, NOT that it is on now: read the
    // current setting before telling the admin a re-import will bring them back.
    if (counts.delete > 0) {
      const { machineLearning, metadata } = await this.getConfig({ withCache: true });
      // The re-scan job skips itself while recognition is off, so the promised new scan would not happen.
      if (!isFacialRecognitionEnabled(machineLearning)) {
        warnings.push({ code: 'rescan-off', count: counts.delete });
      }
      if (metadata.faces.import) {
        warnings.push({ code: 'metadata-import-on', count: counts.delete });
      }
    }
    return warnings;
  }
}
