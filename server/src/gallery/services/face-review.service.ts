import { ForbiddenException, HttpException, Injectable } from '@nestjs/common';
import { AuthDto } from 'src/dtos/auth.dto.js';
import { Permission } from 'src/enum.js';
import type {
  FaceReviewAnswer,
  FaceReviewAnswerResult,
  FaceReviewAnswersDto,
  FaceReviewAnswersResponseDto,
  FaceReviewQueryDto,
  FaceReviewResponseDto,
} from 'src/gallery/dtos/face-review.dto.js';
import { sortFaceReview, type FaceReviewCandidate } from 'src/gallery/utils/face-review.js';
import { resolveMinimumFaceCount } from 'src/gallery/utils/people-config.js';
import { frameTimeForPlayer } from 'src/gallery/utils/video-faces.js';
import { BaseService } from 'src/services/base.service.js';
import { FaceSuggestionService } from 'src/services/face-suggestion.service.js';
import { PersonService } from 'src/services/person.service.js';
import { isGranted } from 'src/utils/access.js';
import { asDateTimeString } from 'src/utils/date.js';
import { isFaceSuggestionEnabled } from 'src/utils/misc.js';

type Question = FaceReviewCandidate & { personIds: string[] };

const FACES_PER_GROUP = 6;
const PEOPLE_PER_QUESTION = 3;

/** Everything an answer may do. The routes carry one permission each, so an API key is checked for the rest here. */
const ANSWER_PERMISSIONS = [Permission.PersonCreate, Permission.PersonUpdate, Permission.PersonMerge];

const errorCode = (error: unknown): string => {
  if (!(error instanceof HttpException)) {
    return 'failed';
  }
  const code = (error.getResponse() as { code?: string })?.code;
  // requireAccess answers 400 both for a missing row and for someone else's, and so does this
  return code ?? (error.getStatus() === 400 ? 'not_found' : 'failed');
};

/**
The face review queue (specs/2026-12-26-face-review-queue-design.md): the caller's own unnamed groups and suggested
faces as one list of questions, and the answers to them. Owner-only on both ends. It adds no rules of its own about
people: the questions come from the records face suggestions keep, and the answers go through the services the People
page uses.
*/
@Injectable()
export class FaceReviewService extends BaseService {
  private people?: PersonService;
  private suggestions?: FaceSuggestionService;

  private get personService() {
    this.people ??= BaseService.create(PersonService, this);
    return this.people;
  }

  private get faceSuggestionService() {
    this.suggestions ??= BaseService.create(FaceSuggestionService, this);
    return this.suggestions;
  }

  async getQuestions(auth: AuthDto, { size, skipIds }: FaceReviewQueryDto): Promise<FaceReviewResponseDto> {
    const config = await this.getConfig({ withCache: true });
    if (!isFaceSuggestionEnabled(config.machineLearning)) {
      return { enabled: false, total: 0, questions: [] };
    }

    const ownerId = auth.user.id;
    const { maxDistance, suggestions } = config.machineLearning.facialRecognition;
    const minimumFaceCount = resolveMinimumFaceCount(config, await this.userRepository.getMetadata(ownerId));
    const [groups, pending] = await Promise.all([
      this.faceReviewRepository.getUnnamedGroups(ownerId, { minimumFaceCount, maxDistance: suggestions.maxDistance }),
      this.facePersonVerdictRepository.getPendingForOwner(ownerId, {
        maxDistance,
        suggestionMaxDistance: suggestions.maxDistance,
      }),
    ]);

    // closest first, so a face suggested for several people is asked once, about the closest
    const faces = new Map<string, Question>();
    for (const { assetFaceId, personId, distance } of pending) {
      const known = faces.get(assetFaceId);
      if (known) {
        known.personIds.push(personId);
      } else {
        faces.set(assetFaceId, { id: assetFaceId, kind: 'face', photoCount: 1, distance, personIds: [personId] });
      }
    }

    const skipped = new Set(skipIds);
    const questions: Question[] = [...groups.map((group) => ({ ...group, kind: 'group' as const })), ...faces.values()];
    const open = sortFaceReview(questions.filter(({ id }) => !skipped.has(id)));

    return {
      enabled: true,
      total: open.length,
      questions: await this.withDetails(ownerId, open.slice(0, size)),
    };
  }

  private async withDetails(ownerId: string, questions: Question[]): Promise<FaceReviewResponseDto['questions']> {
    const idsOf = (kind: Question['kind']) => questions.filter((it) => it.kind === kind).map(({ id }) => id);
    const singleFaceIds = idsOf('face');
    const [groupFaces, closestPeople] = await Promise.all([
      this.faceReviewRepository.getGroupFaces(ownerId, idsOf('group'), FACES_PER_GROUP),
      this.faceReviewRepository.getClosestPeople(ownerId, singleFaceIds),
    ]);

    const faceIds = new Map<string, string[]>(singleFaceIds.map((id) => [id, [id]]));
    for (const { groupId, assetFaceId } of groupFaces) {
      faceIds.set(groupId, [...(faceIds.get(groupId) ?? []), assetFaceId]);
    }
    const personIds = new Map(
      questions.map((question) => [
        question.id,
        [...new Set([...question.personIds, ...(closestPeople.get(question.id) ?? [])])].slice(0, PEOPLE_PER_QUESTION),
      ]),
    );

    const [faces, people] = await Promise.all([
      this.faceReviewRepository.getFaces(ownerId, faceIds.values().toArray().flat()),
      this.faceReviewRepository.getPeople(ownerId, [...new Set(personIds.values().toArray().flat())]),
    ]);
    const facesById = new Map(faces.map((face) => [face.assetFaceId, face]));
    const peopleById = new Map(people.map((person) => [person.id, person]));

    return questions.map(({ id, kind, photoCount, distance }) => ({
      id,
      kind,
      photoCount,
      hasMatch: distance !== null,
      people: personIds
        .get(id)!
        .map((personId) => peopleById.get(personId))
        .filter((person) => person !== undefined)
        .map(({ id, name, updatedAt }) => ({ id, name, updatedAt: updatedAt.toISOString() })),
      faces: (faceIds.get(id) ?? [])
        .map((faceId) => facesById.get(faceId))
        .filter((face) => face !== undefined)
        .map(({ frameTimeSeconds, trimStart, trimEnd, fileCreatedAt, ...face }) => ({
          ...face,
          fileCreatedAt: asDateTimeString(fileCreatedAt) ?? undefined,
          videoFrameTime: frameTimeForPlayer({ frameTimeSeconds, trimStart, trimEnd }),
        })),
    }));
  }

  async saveAnswers(auth: AuthDto, { answers }: FaceReviewAnswersDto): Promise<FaceReviewAnswersResponseDto> {
    if (auth.apiKey && !isGranted({ requested: ANSWER_PERMISSIONS, current: auth.apiKey.permissions })) {
      throw new ForbiddenException(`Missing required permission: ${ANSWER_PERMISSIONS.join(', ')}`);
    }

    const results: FaceReviewAnswerResult[] = [];
    // in order: a later answer may name a person an earlier one created
    for (const answer of answers) {
      try {
        const result =
          answer.kind === 'group' ? await this.answerGroup(auth, answer) : await this.answerFace(auth, answer);
        results.push({ id: answer.id, ...result });
      } catch (error: unknown) {
        const code = errorCode(error);
        if (code === 'failed') {
          this.logger.error(`Unable to save a face review answer: ${error}`, (error as Error)?.stack);
        }
        results.push({ id: answer.id, acted: false, error: code });
      }
    }
    return { results };
  }

  private async answerGroup(auth: AuthDto, dto: FaceReviewAnswer): Promise<Omit<FaceReviewAnswerResult, 'id'>> {
    const { id, answer, personId, name, confirmCrossOwner } = dto;
    await this.requireAccess({
      auth,
      permission: Permission.PersonUpdate,
      ids: new Set(personId ? [id, personId] : [id]),
    });

    // The answer was about an unnamed group. If it was named in the meantime, merging it away would lose that name.
    const group = await this.personRepository.getByGroupIdOnly(id);
    if (!group || group.name.trim() !== '' || group.isHidden || personId === id) {
      return { acted: false };
    }

    switch (answer) {
      case 'same': {
        await this.requireAccess({ auth, permission: Permission.PersonMerge, ids: [id] });
        const faceIds = await this.faceReviewRepository.getFaceIds(auth.user.id, id);
        const [result] = await this.personService.mergePerson(auth, personId!, { ids: [id], confirmCrossOwner });
        if (!result?.success) {
          return { acted: false, error: 'failed' };
        }
        // The newer decision wins over an earlier "different person", as in FaceAssignmentService.assignFaces.
        const identity = await this.faceIdentityRepository.ensurePersonIdentity(personId!);
        await this.facePersonVerdictRepository.clearNegativeForTarget(
          { personGroupId: personId, identityId: identity.id },
          faceIds,
        );
        return { acted: true, personId };
      }

      // A "no" about a group is a "no" about each of its faces, in the records face suggestions and cleanup already
      // honour. It follows the faces if the group is merged, split or recognised again.
      case 'different': {
        const identity = await this.faceIdentityRepository.ensurePersonIdentity(personId!);
        const faceIds = await this.faceReviewRepository.getFaceIds(auth.user.id, id);
        const written = await this.facePersonVerdictRepository.markRejectedMany(
          faceIds.map((assetFaceId) => ({ personGroupId: personId!, assetFaceId, identityId: identity.id })),
          { source: 'suggestion', actorId: auth.user.id },
        );
        return { acted: written > 0 };
      }

      case 'name': {
        await this.personService.update(auth, id, { name });
        return { acted: true, personId: id };
      }

      case 'hide': {
        await this.personService.update(auth, id, { isHidden: true });
        return { acted: true };
      }
    }
  }

  private async answerFace(auth: AuthDto, dto: FaceReviewAnswer): Promise<Omit<FaceReviewAnswerResult, 'id'>> {
    const { id, answer, personId, name } = dto;
    await this.requireAccess({ auth, permission: Permission.PersonCreate, ids: [id] });
    if (personId) {
      await this.requireAccess({ auth, permission: Permission.PersonUpdate, ids: [personId] });
    }

    if (!(await this.faceReviewRepository.getUnassignedFace(id))) {
      return { acted: false };
    }

    switch (answer) {
      case 'same': {
        // someone else than suggested has no suggestion to confirm
        if (!(await this.faceSuggestionService.confirmFaceSuggestion(auth, personId!, id))) {
          await this.personService.reassignFacesById(auth, personId!, { id });
        }
        return { acted: true, personId };
      }

      case 'different': {
        return { acted: await this.faceSuggestionService.rejectFaceSuggestion(auth, personId!, id) };
      }

      case 'name': {
        const person = await this.personService.create(auth, { name });
        await this.personService.reassignFacesById(auth, person.id, { id });
        return { acted: true, personId: person.id };
      }

      case 'hide': {
        const personIds = await this.facePersonVerdictRepository.getPendingPersonIds(auth.user.id, id);
        for (const suggestedId of personIds) {
          await this.faceSuggestionService.ignoreFaceSuggestion(auth, suggestedId, id);
        }
        return { acted: personIds.length > 0 };
      }
    }
  }
}
