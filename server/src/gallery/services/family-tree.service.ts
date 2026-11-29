import {
  BadRequestException,
  ConflictException,
  ForbiddenException,
  Injectable,
  NotFoundException,
} from '@nestjs/common';
import type { Transaction } from 'kysely';
import { createHash } from 'node:crypto';
import sharp from 'sharp';
import { OnEvent } from 'src/decorators.js';
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { mapUser } from 'src/dtos/user.dto.js';
import { JobName } from 'src/enum.js';
import type {
  FamilyMemberResponseDto,
  FamilyOperationDto,
  FamilySelfResponseDto,
  FamilySelfUpdateDto,
  FamilyTreeCandidatesQueryDto,
  FamilyTreeChangeResponseDto,
  FamilyTreeChangesDto,
  FamilyTreeCreateDto,
  FamilyTreeListQueryDto,
  FamilyTreeMatchDto,
  FamilyTreePeopleQueryDto,
  FamilyTreePersonResponseDto,
  FamilyTreeProfileDto,
  FamilyTreeResponseDto,
  FamilyTreeSpaceCountResponseDto,
  FamilyTreeSummaryResponseDto,
  FamilyTreeUpdateDto,
  FamilyTreeUserShareDto,
} from 'src/gallery/dtos/family-tree.dto.js';
import type { ScopedPersonProfileRefDto } from 'src/gallery/dtos/person.dto.js';
import { FamilyOperationType, FamilyTreeRole, SharedSpaceActivityType, SharedSpaceRole } from 'src/gallery/enum.js';
import type { FamilySyncRow } from 'src/gallery/repositories/family-tree.repository.js';
import { retryOnDeadlock } from 'src/gallery/utils/database.js';
import { touchedRows, type FamilyCrossing, type FamilySharedField } from 'src/gallery/utils/family-change.js';
import {
  FAMILY_PORTRAIT_LIMIT,
  FAMILY_TREES_PER_OWNER_LIMIT,
  FamilyConflictError,
  FamilyRuleError,
  assertFamilyRules,
  cloneFamilyGraph,
  diffFamilyGraph,
  isEmptyDiff,
  settlePlaceholder,
  type FamilyGraph,
  type FamilyGraphDiff,
  type FamilyPhotoLink,
  type FamilyPortrait,
} from 'src/gallery/utils/family-graph.js';
import {
  applyFamilyOperations,
  type FamilyCopySource,
  type FamilyOperationContext,
} from 'src/gallery/utils/family-operations.js';
import { assertUntouched, inverseOf, previousPhotos, restoreFamilyGraph } from 'src/gallery/utils/family-undo.js';
import { isPostgresUniqueViolation } from 'src/gallery/utils/postgres-errors.js';
import type { ArgOf } from 'src/repositories/event.repository.js';
import type { MemberProfile } from 'src/repositories/face-identity.repository.js';
import type { DB } from 'src/schema/index.js';
import { BaseService } from 'src/services/base.service.js';

const NOT_FOUND = 'Family tree not found';
const INVALID_OPERATION = 'Invalid operation';
const INVALID_SOURCE = 'This person cannot be copied';
const PREVIEW_MEMBERS = 200;
const PREVIEW_TREES = 50;
const PEOPLE_LIMIT = 200;
const CANDIDATE_LIMIT = 20;
export const PORTRAIT_SIZE = 512;

type Trx = Transaction<DB>;
type ChangeInput = {
  /** Profile references by operation index. */
  profiles: Map<number, ScopedPersonProfileRefDto>;
  /** Copy sources by operation index. */
  sources: Map<number, { treeId: string; memberId: string; link: boolean }>;
  /** Members whose photo link this may change. */
  touches: string[];
  mutate: (graph: FamilyGraph, context: FamilyOperationContext) => void;
};

/** Family trees (specs/2026-11-29-family-trees-design.md). Every method resolves the caller's role itself. */
@Injectable()
export class FamilyTreeService extends BaseService {
  // ---------- trees ----------

  async list(auth: AuthDto, { spaceId }: FamilyTreeListQueryDto): Promise<FamilyTreeSummaryResponseDto[]> {
    await this.requireFeature(auth);
    if (spaceId) {
      await this.requireSpaceMember(auth, spaceId);
    }
    const roles = await this.familyTreeRepository.getRoles(auth.user.id);
    let trees = await this.familyTreeRepository.getTrees(roles.keys().toArray());
    const spaces = await this.familyTreeRepository.getSpaces(trees.map((tree) => tree.id));
    if (spaceId) {
      const inSpace = new Set(spaces.filter((space) => space.id === spaceId).map((space) => space.treeId));
      trees = trees.filter((tree) => inSpace.has(tree.id));
    }

    const ids = trees.map((tree) => tree.id);
    const summaries = await this.familyTreeRepository.getSummaries(ids);
    // Anyone can share trees with this user, so only small ones, and only so many, are read in full.
    const previews = await this.familyTreeRepository.loadGraphs(
      ids.filter((id) => (summaries.get(id)?.members ?? 0) <= PREVIEW_MEMBERS).slice(0, PREVIEW_TREES),
    );
    for (const graph of previews.values()) {
      for (const member of graph.members.values()) {
        member.notes = '';
      }
    }
    const sharing = await this.getSharing(auth, ids, roles);
    const profiles = await this.resolveProfiles(auth, previews.values().toArray());

    return trees.map((tree) => {
      const graph = previews.get(tree.id);
      const summary = summaries.get(tree.id);
      return {
        id: tree.id,
        name: tree.name,
        role: roles.get(tree.id)!,
        ...sharing.get(tree.id)!,
        peopleCount: summary?.people ?? 0,
        since: summary?.since ?? null,
        ...(graph && this.mapGraph(graph, FamilyTreeRole.Viewer, profiles, null, [])),
      };
    });
  }

  async getSpaceCount(auth: AuthDto, spaceId: string): Promise<FamilyTreeSpaceCountResponseDto> {
    await this.requireFeature(auth);
    await this.requireSpaceMember(auth, spaceId);
    return { count: await this.familyTreeRepository.countInSpace(spaceId) };
  }

  async create(auth: AuthDto, dto: FamilyTreeCreateDto): Promise<FamilyTreeResponseDto> {
    await this.requireFeature(auth);
    if ((await this.familyTreeRepository.countOwned(auth.user.id)) >= FAMILY_TREES_PER_OWNER_LIMIT) {
      throw new BadRequestException(`You can have at most ${FAMILY_TREES_PER_OWNER_LIMIT} family trees`);
    }
    const id = await this.familyTreeRepository.transaction(async (trx) => {
      const tree = await this.familyTreeRepository.create({ name: dto.name, ownerId: auth.user.id }, trx);
      if (dto.spaceId) {
        await this.requireSpaceEditor(auth, dto.spaceId, trx);
        await this.familyTreeRepository.linkSpace(tree.id, dto.spaceId, auth.user.id, trx);
      }
      return tree.id;
    });
    if (dto.spaceId) {
      await this.logSpace(dto.spaceId, auth.user.id, SharedSpaceActivityType.FamilyTreeLink, id);
    }
    return this.get(auth, id);
  }

  async get(auth: AuthDto, id: string): Promise<FamilyTreeResponseDto> {
    const role = await this.requireRole(auth, id, FamilyTreeRole.Viewer);
    return this.buildTree(auth, id, role);
  }

  async update(auth: AuthDto, id: string, dto: FamilyTreeUpdateDto): Promise<FamilyTreeResponseDto> {
    const role = await this.requireRole(auth, id, FamilyTreeRole.Owner);
    await this.familyTreeRepository.rename(id, dto.name);
    return this.buildTree(auth, id, role);
  }

  async delete(auth: AuthDto, id: string): Promise<void> {
    await this.requireRole(auth, id, FamilyTreeRole.Owner);
    await this.inTransaction(async (trx) => {
      await this.lockAffected(trx, id, []);
      await this.familyTreeRepository.delete(id, trx);
    });
  }

  // ---------- sharing ----------

  async shareWithUser(auth: AuthDto, id: string, userId: string, { role }: FamilyTreeUserShareDto) {
    await this.requireRole(auth, id, FamilyTreeRole.Owner);
    const user = userId === auth.user.id ? undefined : await this.userRepository.get(userId, { withDeleted: false });
    if (!user) {
      throw new BadRequestException('User not found');
    }
    await this.familyTreeRepository.shareWithUser(id, userId, role);
    return this.get(auth, id);
  }

  async unshareWithUser(auth: AuthDto, id: string, userId: string): Promise<void> {
    const leaving = userId === auth.user.id;
    await this.requireRole(auth, id, leaving ? FamilyTreeRole.Viewer : FamilyTreeRole.Owner);
    if (!(await this.familyTreeRepository.unshareWithUser(id, userId))) {
      throw new NotFoundException('Not shared with this user');
    }
  }

  async linkSpace(auth: AuthDto, id: string, spaceId: string): Promise<FamilyTreeResponseDto> {
    await this.requireRole(auth, id, FamilyTreeRole.Owner);
    const isLinked = await this.familyTreeRepository.transaction(async (trx) => {
      await this.familyTreeRepository.lockTrees([id], trx);
      await this.requireRole(auth, id, FamilyTreeRole.Owner, trx);
      await this.requireSpaceEditor(auth, spaceId, trx);
      return this.familyTreeRepository.linkSpace(id, spaceId, auth.user.id, trx);
    });
    if (isLinked) {
      await this.logSpace(spaceId, auth.user.id, SharedSpaceActivityType.FamilyTreeLink, id);
    }
    return this.get(auth, id);
  }

  async unlinkSpace(auth: AuthDto, id: string, spaceId: string): Promise<void> {
    const role = await this.requireRole(auth, id, FamilyTreeRole.Viewer);
    if (role !== FamilyTreeRole.Owner) {
      const member = await this.familyTreeRepository.getSpaceRole(spaceId, auth.user.id);
      if (!member) {
        throw new NotFoundException('Space not found');
      }
      if (!isSpaceEditor(member.role)) {
        throw new ForbiddenException('Only editors can unlink a family tree');
      }
    }
    if (!(await this.familyTreeRepository.unlinkSpace(id, spaceId))) {
      throw new NotFoundException('Space not found');
    }
    await this.logSpace(spaceId, auth.user.id, SharedSpaceActivityType.FamilyTreeUnlink, id);
  }

  // ---------- me ----------

  async getSelf(auth: AuthDto): Promise<FamilySelfResponseDto> {
    await this.requireFeature(auth);
    const self = await this.familyTreeRepository.getSelf(auth.user.id);
    if (!self) {
      return { profile: null };
    }
    const profiles = await this.faceIdentityRepository.resolveMemberProfiles(auth.user.id, [self.identityId]);
    const found = profiles.get(self.identityId);
    return { profile: found ? mapProfile(found) : null };
  }

  async setSelf(auth: AuthDto, dto: FamilySelfUpdateDto): Promise<FamilySelfResponseDto> {
    await this.requireFeature(auth);
    const resolved = await this.resolveReference(auth, dto.profile);
    await this.familyTreeRepository.transaction(async (trx) => {
      if (!(await this.familyTreeRepository.lockIdentities([resolved.identityId], trx))) {
        throw new ConflictException('This person changed. Try again.');
      }
      const { identityId, viaSpace, spaceId } = resolved;
      await this.familyTreeRepository.setSelf(auth.user.id, { identityId, viaSpace, spaceId }, trx);
    });
    return this.getSelf(auth);
  }

  async clearSelf(auth: AuthDto): Promise<void> {
    await this.requireFeature(auth);
    await this.familyTreeRepository.clearSelf(auth.user.id);
  }

  // ---------- people to add ----------

  async getPeople(auth: AuthDto, id: string, dto: FamilyTreePeopleQueryDto): Promise<FamilyTreePersonResponseDto[]> {
    await this.requireRole(auth, id, FamilyTreeRole.Editor);
    if (dto.spaceId) {
      await this.requireSpaceMember(auth, dto.spaceId);
      const linked = await this.familyTreeRepository.getSpaces([id]);
      if (linked.every((space) => space.id !== dto.spaceId)) {
        throw new NotFoundException('Space not found');
      }
    }
    const query = dto.query?.trim() || undefined;
    const { machineLearning } = await this.getConfig({ withCache: true });
    const fromSpaces = await this.familyTreeRepository.getSpacePeopleIdentityIds(id, auth.user.id, {
      query,
      spaceId: dto.spaceId,
      limit: PEOPLE_LIMIT,
    });
    const own = await this.faceIdentityRepository.getAccessiblePeopleIdentityPage({
      userId: auth.user.id,
      withHidden: false,
      limit: PEOPLE_LIMIT,
      offset: 0,
      minimumFaceCount: machineLearning.facialRecognition.minFaces,
      searchName: query,
    });
    const ownIds = own.map((row) => row.identityId);
    const order = dto.spaceId ? [...fromSpaces, ...ownIds] : [...ownIds, ...fromSpaces];
    const graph = await this.familyTreeRepository.loadGraph(id);
    const present = new Set(graph.photos.values().map((photo) => photo.identityId));
    const identityIds = [...new Set(order)].filter((identityId) => !present.has(identityId)).slice(0, PEOPLE_LIMIT);
    const profiles = await this.faceIdentityRepository.resolveMemberProfiles(auth.user.id, identityIds);
    const matches = await this.getMatches(auth, id, profiles.keys().toArray());

    return identityIds
      .filter((identityId) => profiles.has(identityId))
      .map((identityId) => {
        const profile = profiles.get(identityId)!;
        return {
          name: profile.ownName,
          birthDate: profile.person.birthDate ?? null,
          profile: mapProfile(profile),
          matches: matches.get(identityId) ?? [],
        };
      });
  }

  async getCandidates(
    auth: AuthDto,
    id: string,
    { query }: FamilyTreeCandidatesQueryDto,
  ): Promise<FamilyTreeMatchDto[]> {
    await this.requireRole(auth, id, FamilyTreeRole.Editor);
    const trees = await this.getOtherEditableTrees(auth, id);
    const found = await this.familyTreeRepository.searchMembers(
      trees.map((tree) => tree.id),
      { query, limit: CANDIDATE_LIMIT * 2 },
    );
    const syncs = await this.familyTreeRepository.getSyncs({ memberIds: found.map((member) => member.id) });
    const linkedHere = new Set(syncs.filter((sync) => sync.otherTreeId === id).map((sync) => sync.memberId));
    const matches = await this.mapMatches(
      auth,
      trees,
      found.map((member) => member.id).filter((memberId) => !linkedHere.has(memberId)),
    );
    return matches.slice(0, CANDIDATE_LIMIT);
  }

  // ---------- changes ----------

  async change(auth: AuthDto, id: string, dto: FamilyTreeChangesDto): Promise<FamilyTreeChangeResponseDto> {
    const input: ChangeInput = {
      profiles: new Map(),
      sources: new Map(),
      touches: dto.operations.flatMap(({ memberId, otherMemberId }) =>
        [memberId, otherMemberId].filter((value) => value !== undefined),
      ),
      mutate: (graph, context) => applyFamilyOperations(graph, dto.operations, context),
    };
    for (const [index, operation] of dto.operations.entries()) {
      collectReferences(input, index, operation);
    }
    return this.runChange(auth, id, input);
  }

  async setPortrait(auth: AuthDto, id: string, memberId: string, version: number | undefined, file: Buffer) {
    await this.requireRole(auth, id, FamilyTreeRole.Editor);
    const data = await toPortrait(file);
    const portrait = {
      data,
      contentType: 'image/jpeg',
      checksum: createHash('sha1').update(data).digest('hex'),
    };
    return this.runChange(auth, id, portraitChange(memberId, version, portrait));
  }

  async deletePortrait(auth: AuthDto, id: string, memberId: string, version: number | undefined) {
    return this.runChange(auth, id, portraitChange(memberId, version, null));
  }

  async getPortrait(auth: AuthDto, id: string, memberId: string) {
    await this.requireRole(auth, id, FamilyTreeRole.Viewer);
    const portrait = await this.familyTreeRepository.getPortrait(id, memberId);
    if (!portrait) {
      throw new NotFoundException('Portrait not found');
    }
    return portrait;
  }

  private async runChange(auth: AuthDto, id: string, input: ChangeInput): Promise<FamilyTreeChangeResponseDto> {
    // Outside the transaction: cheap refusals, and profile resolution, which reads with its own connection.
    await this.requireRole(auth, id, FamilyTreeRole.Editor);
    const photos = new Map<number, FamilyPhotoLink>();
    for (const [index, reference] of input.profiles) {
      photos.set(index, await this.resolveReference(auth, reference));
    }

    const changeId = await this.inTransaction(async (trx) => {
      const sourceMemberIds = input.sources
        .values()
        .map((source) => source.memberId)
        .toArray();
      const expectedSources = await this.familyTreeRepository.getMembers(sourceMemberIds, trx);
      const sourceIdentities = expectedSources.map((row) => row.identityId).filter((value) => value !== null);

      // One lock order for every path: identities, then trees, then members.
      // Links that go away count too: the undo record keeps them, and a merge must not be waiting on their rows.
      const linked = await this.getLinkedIdentities(trx, id, input.touches);
      const wanted = [...photos.values().map((photo) => photo.identityId), ...sourceIdentities, ...linked];
      if (!(await this.familyTreeRepository.lockIdentities(wanted, trx))) {
        throw new FamilyConflictError('This person changed. Try again.');
      }
      const treeOf = new Map(expectedSources.map((row) => [row.id, row.treeId]));
      if (input.sources.values().some((source) => treeOf.get(source.memberId) !== source.treeId)) {
        throw new FamilyRuleError(INVALID_SOURCE);
      }
      // Refused before anything in another tree is locked.
      const sourceRoles = await this.familyTreeRepository.getRoles(
        auth.user.id,
        input.sources
          .values()
          .map((source) => source.treeId)
          .toArray(),
        trx,
      );
      if (input.sources.values().some((source) => !canEdit(sourceRoles.get(source.treeId)))) {
        throw new FamilyRuleError(INVALID_SOURCE);
      }
      for (const [index, reference] of input.profiles) {
        // Resolved before the lock: the person may have been detached from that identity in between.
        const now =
          reference.type === 'person'
            ? await this.familyTreeRepository.getOwnPersonIdentity(reference.id, auth.user.id, trx)
            : await this.familyTreeRepository.getSpacePersonIdentity(
                reference.spaceId!,
                reference.id,
                auth.user.id,
                trx,
              );
        if (now?.identityId !== photos.get(index)!.identityId) {
          throw new FamilyConflictError('This person changed. Try again.');
        }
      }
      await this.lockAffected(trx, id, sourceMemberIds);
      await this.requireRole(auth, id, FamilyTreeRole.Editor, trx);
      const linkedNow = await this.getLinkedIdentities(trx, id, input.touches);
      if (!linkedNow.isSubsetOf(new Set(wanted))) {
        throw new FamilyConflictError('This person changed. Try again.');
      }
      const copies = await this.loadSources(auth, trx, id, input.sources, new Set(sourceIdentities));

      const before = await this.familyTreeRepository.loadGraph(id, trx);
      const after = cloneFamilyGraph(before);
      const context: FamilyOperationContext = {
        actorId: auth.user.id,
        photos,
        copies,
        links: [],
        endedSyncIds: [],
      };
      input.mutate(after, context);
      assertFamilyRules(after);
      const diff = diffFamilyGraph(before, after);
      if (isEmptyDiff(diff) && context.endedSyncIds.length === 0) {
        return null;
      }
      const addedMembers = [...diff.members].filter(([, { before }]) => !before).map(([memberId]) => memberId);
      const addedPartnerships = [...diff.partnerships].filter(([, { before }]) => !before).map(([key]) => key);
      if (!(await this.familyTreeRepository.claimIds(id, [...addedMembers, ...addedPartnerships], trx))) {
        throw new FamilyRuleError(INVALID_OPERATION);
      }

      const syncs = await this.familyTreeRepository.getSyncs({ treeId: id }, trx);
      const inverse = inverseOf(diff);
      const keptPhotos = previousPhotos(diff);
      const keptPortraits = await this.familyTreeRepository.getPortraitData(
        [...diff.portraits].filter(([, change]) => change.before).map(([memberId]) => memberId),
        trx,
      );

      const revision = await this.familyTreeRepository.bumpRevision(id, trx);
      await this.familyTreeRepository.writeDiff(id, diff, revision, trx);

      // Agreements a removal or a kept place ends, and those ended by hand.
      const gone = new Set(
        [...diff.members].filter(([, { after }]) => !after || after.isPlaceholder).map(([memberId]) => memberId),
      );
      const ended = syncs.filter((sync) => gone.has(sync.memberId) || context.endedSyncIds.includes(sync.id));
      if (context.endedSyncIds.some((syncId) => syncs.every((sync) => sync.id !== syncId))) {
        throw new FamilyConflictError('This agreement has already ended');
      }
      const heldBefore = await this.holding(trx, id, ended);
      await this.familyTreeRepository.deleteSyncs(
        ended.map((sync) => sync.id),
        trx,
      );
      // A lapsed agreement had already ended, and was shown to nobody: undo must not bring it to life.
      inverse.endedSyncs = ended
        .filter((sync) => heldBefore.has(sync.id))
        .map(({ memberId, otherMemberId }) => ({ memberId, otherMemberId }));

      const live = syncs.filter((sync) => !ended.includes(sync));
      inverse.crossings = await this.cross(trx, id, { before, after, diff, syncs: live });

      for (const link of context.links) {
        inverse.madeSyncs.push(...(await this.makeAgreements(auth, trx, id, link)));
      }

      return this.familyTreeRepository.addChange(
        {
          treeId: id,
          actorId: auth.user.id,
          revision,
          inverse,
          touched: touchedRows(diff, revision),
          photos: keptPhotos,
          portraits: keptPortraits,
        },
        trx,
      );
    });

    return { changeId, tree: await this.get(auth, id) };
  }

  async undo(auth: AuthDto, id: string, changeId: string): Promise<FamilyTreeChangeResponseDto> {
    await this.requireRole(auth, id, FamilyTreeRole.Editor);

    await this.inTransaction(async (trx) => {
      const known = await this.familyTreeRepository.getChange(changeId, id, auth.user.id, trx);
      if (!known) {
        throw new NotFoundException('Change not found');
      }
      // An identity deleted since took its row with it, so every one left can be locked.
      await this.familyTreeRepository.lockIdentities(
        known.photos
          .values()
          .map((photo) => photo.identityId)
          .toArray(),
        trx,
      );
      await this.lockAffected(
        trx,
        id,
        known.inverse.endedSyncs.map((sync) => sync.otherMemberId),
      );
      await this.requireRole(auth, id, FamilyTreeRole.Editor, trx);
      const change = await this.familyTreeRepository.getChange(changeId, id, auth.user.id, trx);
      if (!change) {
        throw new NotFoundException('Change not found');
      }

      const before = await this.familyTreeRepository.loadGraph(id, trx);
      assertUntouched(before, change.touched);
      const after = cloneFamilyGraph(before);
      restoreFamilyGraph(after, change.inverse, change.photos, change.portraits);
      assertFamilyRules(after);
      const diff = diffFamilyGraph(before, after);

      const added = [...diff.members].filter(([, { before }]) => !before).map(([memberId]) => memberId);
      const addedPartnerships = [...diff.partnerships].filter(([, { before }]) => !before).map(([key]) => key);
      if (!(await this.familyTreeRepository.claimIds(id, [...added, ...addedPartnerships], trx))) {
        throw new FamilyConflictError('Something changed since');
      }

      const revision = await this.familyTreeRepository.bumpRevision(id, trx);
      const syncs = await this.familyTreeRepository.getSyncs({ treeId: id }, trx);
      await this.familyTreeRepository.writeDiff(id, diff, revision, trx);

      const made = new Set(change.inverse.madeSyncs);
      await this.familyTreeRepository.deleteSyncs([...made], trx);
      await this.cross(trx, id, {
        before,
        after,
        diff,
        syncs: syncs.filter((sync) => !made.has(sync.id)),
        only: change.inverse.crossings,
      });
      await this.restoreAgreements(auth, trx, id, change.inverse.endedSyncs);
      await this.familyTreeRepository.deleteChange(changeId, trx);
    });

    return { changeId: null, tree: await this.get(auth, id) };
  }

  // ---------- agreements between trees ----------

  /** The identities behind these members of a tree, and behind those kept in step with them. */
  private async getLinkedIdentities(trx: Trx, treeId: string, memberIds: string[]): Promise<Set<string>> {
    const members = await this.familyTreeRepository.getMembers(memberIds, trx);
    const own = members.filter((member) => member.treeId === treeId);
    const syncs = await this.familyTreeRepository.getSyncs({ memberIds: own.map((member) => member.id) }, trx);
    const others = await this.familyTreeRepository.getMembers(
      syncs.map((sync) => sync.otherMemberId),
      trx,
    );
    return new Set([...own, ...others].map((member) => member.identityId).filter((value) => value !== null));
  }

  /** Locks this tree and every tree reachable through an agreement. */
  private async lockAffected(trx: Trx, id: string, otherMemberIds: string[]) {
    const affected = async () => {
      const mine = await this.familyTreeRepository.getSyncs({ treeId: id }, trx);
      const others = await this.familyTreeRepository.getMembers(otherMemberIds, trx);
      const theirs = await this.familyTreeRepository.getSyncs({ memberIds: otherMemberIds }, trx);
      return new Set([
        id,
        ...mine.map((sync) => sync.otherTreeId),
        ...others.map((member) => member.treeId),
        ...theirs.map((sync) => sync.otherTreeId),
      ]);
    };

    const wanted = await affected();
    const locked = await this.familyTreeRepository.lockTrees([...wanted], trx);
    if (!locked.has(id)) {
      throw new NotFoundException(NOT_FOUND);
    }
    const now = await affected();
    if (!now.isSubsetOf(wanted)) {
      // Locking more now would be out of order. The transaction starts over and reads the larger set.
      throw new FamilyLockError();
    }
  }

  /** The agreements whose maker can edit both trees right now. */
  private async holding(trx: Trx | undefined, treeId: string, syncs: FamilySyncRow[]): Promise<Set<string>> {
    const holds = new Set<string>();
    for (const makerId of new Set(syncs.map((sync) => sync.linkedById))) {
      const own = syncs.filter((sync) => sync.linkedById === makerId);
      const roles = await this.familyTreeRepository.getRoles(
        makerId,
        [treeId, ...own.map((sync) => sync.otherTreeId)],
        trx,
      );
      for (const sync of own) {
        if (canEdit(roles.get(treeId)) && canEdit(roles.get(sync.otherTreeId))) {
          holds.add(sync.id);
        }
      }
    }
    return holds;
  }

  /**
  Writes the fields a change set to the members kept in step, where the other side still has the value this side had.
  Where it does not, the two had already diverged: nothing is written there and the agreement ends.
  */
  private async cross(
    trx: Trx,
    treeId: string,
    input: {
      before: FamilyGraph;
      after: FamilyGraph;
      diff: FamilyGraphDiff;
      syncs: FamilySyncRow[];
      only?: FamilyCrossing[];
    },
  ): Promise<FamilyCrossing[]> {
    const { before, after, diff } = input;
    const changed = new Map<string, FamilySharedField[]>();
    const note = (memberId: string, field: FamilySharedField) =>
      changed.set(memberId, [...(changed.get(memberId) ?? []), field]);
    for (const [memberId, change] of diff.members) {
      if (!change.before || !change.after || change.after.isPlaceholder) {
        continue;
      }
      if (change.before.name !== change.after.name) {
        note(memberId, 'name');
      }
      if (datesOf(change.before) !== datesOf(change.after)) {
        note(memberId, 'dates');
      }
    }
    for (const memberId of diff.photos.keys()) {
      note(memberId, 'photo');
    }
    for (const memberId of diff.portraits.keys()) {
      note(memberId, 'portrait');
    }

    const relevant = input.syncs.filter((sync) => {
      const isKept = before.members.has(sync.memberId) && after.members.get(sync.memberId)?.isPlaceholder === false;
      return isKept && changed.has(sync.memberId);
    });
    if (relevant.length === 0) {
      return [];
    }

    const holds = await this.holding(trx, treeId, relevant);
    const relevantMembers = await this.familyTreeRepository.getMembers(
      relevant.map((sync) => sync.otherMemberId),
      trx,
    );
    const others = new Map(relevantMembers.map((member) => [member.id, member]));
    const portraitData = await this.familyTreeRepository.getPortraitData(diff.portraits.keys().toArray(), trx);
    const revisions = new Map<string, number>();
    const crossings: FamilyCrossing[] = [];
    const endedIds: string[] = [];

    for (const sync of relevant) {
      const other = others.get(sync.otherMemberId);
      if (!holds.has(sync.id) || !other) {
        endedIds.push(sync.id);
        continue;
      }
      const memberId = sync.memberId;
      const fields = changed
        .get(memberId)!
        .filter((field) => !input.only || input.only.some((item) => item.syncId === sync.id && item.field === field));
      if (fields.length === 0) {
        continue;
      }

      const otherPhoto = other.identityId;
      const same: Record<FamilySharedField, boolean> = {
        name: other.name === before.members.get(memberId)!.name,
        dates: datesOf(other) === datesOf(before.members.get(memberId)!),
        photo: otherPhoto === (before.photos.get(memberId)?.identityId ?? null),
        portrait: other.portraitChecksum === (before.portraits.get(memberId)?.checksum ?? null),
      };
      const newPortrait = after.portraits.get(memberId);
      const overLimit =
        fields.includes('portrait') &&
        !!newPortrait &&
        other.portraitChecksum === null &&
        (await this.familyTreeRepository.countPortraits(other.treeId, trx)) >= FAMILY_PORTRAIT_LIMIT;

      const writable = fields.filter((field) => same[field] && !(field === 'portrait' && overLimit));
      if (writable.length > 0) {
        if (!revisions.has(other.treeId)) {
          revisions.set(other.treeId, await this.familyTreeRepository.bumpRevision(other.treeId, trx));
        }
        const source = after.members.get(memberId)!;
        await this.familyTreeRepository.setMemberFacts(
          other.id,
          {
            ...(writable.includes('name') && { name: source.name }),
            ...(writable.includes('dates') && {
              born: source.born,
              died: source.died,
              bornApprox: source.bornApprox,
              diedApprox: source.diedApprox,
              isDeceased: source.isDeceased,
            }),
          },
          revisions.get(other.treeId)!,
          trx,
        );
        if (writable.includes('photo')) {
          await this.familyTreeRepository.setPhoto(other.id, after.photos.get(memberId) ?? null, trx);
        }
        if (writable.includes('portrait')) {
          const data = newPortrait && { ...newPortrait, data: newPortrait.data ?? portraitData.get(memberId)?.data };
          await this.familyTreeRepository.setPortrait(other.id, data ?? null, trx);
        }
        crossings.push(
          ...writable.map((field) => ({
            syncId: sync.id,
            fromMemberId: memberId,
            toMemberId: other.id,
            field,
          })),
        );
      }
      if (writable.length < fields.length) {
        endedIds.push(sync.id);
      }
    }

    await this.familyTreeRepository.deleteSyncs(endedIds, trx);
    return crossings;
  }

  /** A linked copy: one agreement with its source, and one with each member the source is already in step with. */
  private async makeAgreements(
    auth: AuthDto,
    trx: Trx,
    treeId: string,
    link: { memberId: string; sourceMemberId: string },
  ): Promise<string[]> {
    const [source] = await this.familyTreeRepository.getMembers([link.sourceMemberId], trx);
    if (!source) {
      throw new FamilyRuleError(INVALID_SOURCE);
    }
    const existing = await this.familyTreeRepository.getSyncs({ memberIds: [source.id] }, trx);
    const holds = await this.holding(trx, source.treeId, existing);
    await this.familyTreeRepository.deleteSyncs(
      existing.filter((sync) => !holds.has(sync.id)).map((sync) => sync.id),
      trx,
    );
    const partners = existing.filter((sync) => holds.has(sync.id));
    const roles = await this.familyTreeRepository.getRoles(
      auth.user.id,
      [source.treeId, ...partners.map((sync) => sync.otherTreeId)],
      trx,
    );
    const allowed =
      canEdit(roles.get(source.treeId)) &&
      partners.every((sync) => canEdit(roles.get(sync.otherTreeId)) && sync.otherTreeId !== treeId);
    if (!allowed) {
      throw new FamilyRuleError(INVALID_SOURCE);
    }
    const ids: string[] = [];
    // One after the other: they share a transaction.
    // eslint-disable-next-line unicorn/prefer-array-from-async
    for (const otherMemberId of [source.id, ...partners.map((sync) => sync.otherMemberId)]) {
      ids.push(await this.familyTreeRepository.addSync(link.memberId, otherMemberId, auth.user.id, trx));
    }
    return ids;
  }

  /** Undo brings back only the agreements the undoing user could make now, with them as maker. */
  private async restoreAgreements(
    auth: AuthDto,
    trx: Trx,
    treeId: string,
    ended: { memberId: string; otherMemberId: string }[],
  ) {
    const otherMembers = await this.familyTreeRepository.getMembers(
      ended.map((sync) => sync.otherMemberId),
      trx,
    );
    const others = new Map(otherMembers.map((member) => [member.id, member]));
    const ownMembers = await this.familyTreeRepository.getMembers(
      ended.map((sync) => sync.memberId),
      trx,
    );
    const mine = new Set(ownMembers.filter((member) => member.treeId === treeId).map((member) => member.id));
    const roles = await this.familyTreeRepository.getRoles(
      auth.user.id,
      [treeId, ...others.values().map((member) => member.treeId)],
      trx,
    );
    for (const { memberId, otherMemberId } of ended) {
      const other = others.get(otherMemberId);
      if (!other || other.isPlaceholder || !mine.has(memberId) || !canEdit(roles.get(other.treeId))) {
        continue;
      }
      // One link per tree, as when a link is made.
      const now = await this.familyTreeRepository.getSyncs({ memberIds: [memberId, otherMemberId] }, trx);
      const isTaken = now.some((sync) => sync.otherTreeId === (sync.memberId === memberId ? other.treeId : treeId));
      if (!isTaken) {
        await this.familyTreeRepository.addSync(memberId, otherMemberId, auth.user.id, trx);
      }
    }
  }

  /** Copy sources, all refused the same way whatever is wrong with them. */
  private async loadSources(
    auth: AuthDto,
    trx: Trx,
    treeId: string,
    sources: ChangeInput['sources'],
    lockedIdentities: Set<string>,
  ): Promise<Map<number, FamilyCopySource>> {
    const copies = new Map<number, FamilyCopySource>();
    if (sources.size === 0) {
      return copies;
    }
    const roles = await this.familyTreeRepository.getRoles(
      auth.user.id,
      sources
        .values()
        .map((source) => source.treeId)
        .toArray(),
      trx,
    );
    const memberIds = sources
      .values()
      .map((source) => source.memberId)
      .toArray();
    const rows = await this.familyTreeRepository.getMembers(memberIds, trx);
    const members = new Map(rows.map((member) => [member.id, member]));
    const portraits = await this.familyTreeRepository.getPortraitData(memberIds, trx);

    for (const [index, source] of sources) {
      const member = members.get(source.memberId);
      const usable =
        !!member &&
        member.treeId === source.treeId &&
        source.treeId !== treeId &&
        !member.isPlaceholder &&
        canEdit(roles.get(source.treeId));
      if (!usable) {
        throw new FamilyRuleError(INVALID_SOURCE);
      }
      if (member.identityId && !lockedIdentities.has(member.identityId)) {
        throw new FamilyConflictError('This person changed. Try again.');
      }
      copies.set(index, {
        facts: {
          name: member.name,
          born: member.born,
          died: member.died,
          bornApprox: member.bornApprox,
          diedApprox: member.diedApprox,
          isDeceased: member.isDeceased,
        },
        photo: member.identityId
          ? {
              identityId: member.identityId,
              linkedById: member.linkedById,
              viaSpace: member.viaSpace!,
              spaceId: member.spaceId,
            }
          : undefined,
        portrait: portraits.get(member.id),
      });
    }
    return copies;
  }

  // ---------- events ----------

  @OnEvent({ name: 'JobSuccess' })
  async onJobSuccess({ job }: ArgOf<'JobSuccess'>) {
    // Rides an existing fork job of the nightly run, so upstream's QueueService gains no line.
    if (job.name === JobName.SharedSpaceAlbumGrantReconcileSweep) {
      await this.handleNightly();
    }
  }

  async handleNightly() {
    await this.familyTreeRepository.pruneChanges();

    const lapsed: string[] = [];
    for (const sync of await this.familyTreeRepository.getAllSyncs()) {
      const roles = await this.familyTreeRepository.getRoles(sync.linkedById, [sync.treeAId, sync.treeBId]);
      if (!canEdit(roles.get(sync.treeAId)) || !canEdit(roles.get(sync.treeBId))) {
        lapsed.push(sync.id);
      }
    }
    await this.familyTreeRepository.deleteSyncs(lapsed);

    // A backstop for an owner removed by hand. It never deletes a tree.
    for (const { id } of await this.familyTreeRepository.getOwnerless()) {
      await this.familyTreeRepository.transaction(async (trx) => {
        const successor = await this.familyTreeRepository.getSuccessor(id, null, trx);
        if (successor) {
          await this.familyTreeRepository.handOver(id, successor, trx);
        }
      });
    }
  }

  // ---------- roles ----------

  private async requireFeature(auth: AuthDto) {
    // A shared link carries its owner's user. The routes refuse it already; no tree is ever opened through one.
    if (auth.sharedLink) {
      throw new NotFoundException(NOT_FOUND);
    }
    const { server } = await this.getConfig({ withCache: true });
    if (!server.familyTrees) {
      throw new NotFoundException(NOT_FOUND);
    }
  }

  private async requireRole(auth: AuthDto, id: string, minimum: FamilyTreeRole, trx?: Trx): Promise<FamilyTreeRole> {
    await this.requireFeature(auth);
    const roles = await this.familyTreeRepository.getRoles(auth.user.id, [id], trx);
    const role = roles.get(id);
    if (!role) {
      throw new NotFoundException(NOT_FOUND);
    }
    if (RANK[role] < RANK[minimum]) {
      throw new ForbiddenException('You cannot do this in this family tree');
    }
    return role;
  }

  private async requireSpaceMember(auth: AuthDto, spaceId: string) {
    const member = await this.familyTreeRepository.getSpaceRole(spaceId, auth.user.id);
    if (!member) {
      throw new NotFoundException('Space not found');
    }
    return member.role;
  }

  private async requireSpaceEditor(auth: AuthDto, spaceId: string, trx: Trx) {
    const member = await this.familyTreeRepository.lockSpaceRole(spaceId, auth.user.id, trx);
    if (!member) {
      throw new NotFoundException('Space not found');
    }
    if (!isSpaceEditor(member.role)) {
      throw new ForbiddenException('Only editors can add family trees to this space');
    }
  }

  private async getOtherEditableTrees(auth: AuthDto, id: string) {
    const roles = await this.familyTreeRepository.getRoles(auth.user.id);
    const ids = [...roles].filter(([treeId, role]) => treeId !== id && canEdit(role)).map(([treeId]) => treeId);
    return this.familyTreeRepository.getTrees(ids);
  }

  // ---------- photo links ----------

  /** A profile the caller names, resolved with their own access. Refused the same way whatever is wrong with it. */
  private async resolveReference(
    auth: AuthDto,
    reference: ScopedPersonProfileRefDto,
  ): Promise<FamilyPhotoLink & { profile: MemberProfile }> {
    let identityId: string | null | undefined;
    if (reference.type === 'person') {
      const person = await this.familyTreeRepository.getOwnPerson(reference.id, auth.user.id);
      const identity = person && (await this.faceIdentityRepository.ensurePersonIdentity(person.personGroupId));
      identityId = identity?.id;
    } else {
      const person = await this.familyTreeRepository.getSpacePersonIdentity(
        reference.spaceId!,
        reference.id,
        auth.user.id,
      );
      identityId = person?.identityId;
    }
    const profiles = identityId
      ? await this.faceIdentityRepository.resolveMemberProfiles(auth.user.id, [identityId])
      : undefined;
    const profile = identityId ? profiles?.get(identityId) : undefined;
    if (!identityId || !profile) {
      throw new BadRequestException('Person not found');
    }
    return Object.defineProperty(
      {
        identityId,
        linkedById: auth.user.id,
        viaSpace: reference.type === 'space-person',
        spaceId: reference.type === 'space-person' ? reference.spaceId! : null,
      },
      'profile',
      { value: profile, enumerable: false },
    ) as FamilyPhotoLink & { profile: MemberProfile };
  }

  private resolveProfiles(auth: AuthDto, graphs: FamilyGraph[]): Promise<Map<string, MemberProfile>> {
    const ids = graphs.flatMap((graph) =>
      graph.photos
        .values()
        .map((photo) => photo.identityId)
        .toArray(),
    );
    return this.faceIdentityRepository.resolveMemberProfiles(auth.user.id, ids);
  }

  // ---------- responses ----------

  private async buildTree(auth: AuthDto, id: string, role: FamilyTreeRole): Promise<FamilyTreeResponseDto> {
    const [tree] = await this.familyTreeRepository.getTrees([id]);
    if (!tree) {
      throw new NotFoundException(NOT_FOUND);
    }
    const graph = await this.familyTreeRepository.loadGraph(id);
    const profiles = await this.resolveProfiles(auth, [graph]);
    const self = await this.familyTreeRepository.getSelf(auth.user.id);
    const syncs = canEdit(role) ? await this.getVisibleSyncs(auth, id) : [];
    const sharing = await this.getSharing(auth, [id], new Map([[id, role]]));

    return {
      id,
      name: tree.name,
      role,
      ...sharing.get(id)!,
      ...this.mapGraph(graph, role, profiles, self?.identityId ?? null, syncs),
      ...(canEdit(role) && { revision: tree.revision }),
    };
  }

  private async getVisibleSyncs(auth: AuthDto, id: string) {
    const syncs = await this.familyTreeRepository.getSyncs({ treeId: id });
    const holds = await this.holding(undefined, id, syncs);
    const roles = await this.familyTreeRepository.getRoles(auth.user.id, [
      ...new Set(syncs.map((sync) => sync.otherTreeId)),
    ]);
    const otherTrees = await this.familyTreeRepository.getTrees(roles.keys().toArray());
    const names = new Map(otherTrees.map((tree) => [tree.id, tree.name]));
    return syncs
      .filter((sync) => holds.has(sync.id))
      .map((sync) => ({
        memberId: sync.memberId,
        id: sync.id,
        ...(names.has(sync.otherTreeId) && { treeId: sync.otherTreeId, treeName: names.get(sync.otherTreeId)! }),
      }));
  }

  /** The owner sees every space and user. Anyone else sees only the spaces they belong to themselves. */
  private async getSharing(auth: AuthDto, ids: string[], roles: Map<string, FamilyTreeRole>) {
    const spaces = await this.familyTreeRepository.getSpaces(ids);
    const memberships = await this.familyTreeRepository.getMemberSpaceIds(auth.user.id);
    const mine = new Set(memberships.map((member) => member.spaceId));
    const users = await this.familyTreeRepository.getUsers(ids);
    return new Map(
      ids.map((id) => {
        const isOwner = roles.get(id) === FamilyTreeRole.Owner;
        return [
          id,
          {
            spaces: spaces
              .filter((space) => space.treeId === id && (isOwner || mine.has(space.id)))
              .map(({ id: spaceId, name }) => ({ id: spaceId, name })),
            sharedWithYou: users.some((user) => user.treeId === id && user.id === auth.user.id),
            ...(isOwner && {
              users: users
                .filter((user) => user.treeId === id)
                .map(({ treeId: _, role, ...user }) => ({ user: mapUser(user), role })),
            }),
          },
        ];
      }),
    );
  }

  private mapGraph(
    graph: FamilyGraph,
    role: FamilyTreeRole,
    profiles: Map<string, MemberProfile>,
    selfIdentityId: string | null,
    syncs: { memberId: string; id: string; treeId?: string; treeName?: string }[],
  ) {
    const isEditor = canEdit(role);
    // Only identities that resolve for the caller now are compared or marked.
    const visible = new Map(
      [...graph.photos]
        .filter(([, photo]) => profiles.has(photo.identityId))
        .map(([memberId, photo]) => [memberId, photo.identityId]),
    );
    const byIdentity = new Map<string, string[]>();
    for (const [memberId, identityId] of visible) {
      byIdentity.set(identityId, [...(byIdentity.get(identityId) ?? []), memberId]);
    }

    const members = graph.members
      .values()
      .map((member): FamilyMemberResponseDto => {
        const { version, ...facts } = member;
        const identityId = visible.get(member.id);
        const sameAs = identityId ? byIdentity.get(identityId)!.filter((other) => other !== member.id) : [];
        const portrait = graph.portraits.get(member.id);
        return {
          ...facts,
          ...(portrait && { portraitVersion: portrait.checksum.slice(0, 12) }),
          ...(identityId && { profile: mapProfile(profiles.get(identityId)!) }),
          // Named in the photos after they were linked. Never stored by itself: a tree's names are for all its viewers.
          ...(identityId &&
            facts.name === '' &&
            profiles.get(identityId)!.ownName !== '' && { profileName: profiles.get(identityId)!.ownName }),
          ...(identityId && identityId === selfIdentityId && { isMe: true }),
          ...(sameAs.length > 0 && { sameAs }),
          ...(isEditor && {
            version,
            ...(graph.photos.has(member.id) && !identityId && { hasHiddenLink: true }),
            syncs: syncs.filter((sync) => sync.memberId === member.id).map(({ memberId: _, ...sync }) => sync),
          }),
        };
      })
      .toArray();

    return {
      members,
      partnerships: graph.partnerships
        .values()
        .map(({ createdById: _, version, ...edge }) => ({
          ...edge,
          ...(isEditor && { version }),
        }))
        .toArray(),
      parents: graph.parents
        .values()
        .map(({ sortOrder: _, version, ...edge }) => ({
          ...edge,
          ...(isEditor && { version }),
        }))
        .toArray(),
      openingMemberId: graph.openingMemberId,
    };
  }

  private async getMatches(auth: AuthDto, id: string, identityIds: string[]) {
    const trees = await this.getOtherEditableTrees(auth, id);
    const found = await this.familyTreeRepository.getMembersByIdentity(
      trees.map((tree) => tree.id),
      identityIds,
    );
    const mappedMatches = await this.mapMatches(
      auth,
      trees,
      found.map((member) => member.id),
    );
    const mapped = new Map(mappedMatches.map((match) => [match.memberId, match]));
    const matches = new Map<string, FamilyTreeMatchDto[]>();
    for (const member of found) {
      const match = mapped.get(member.id);
      if (match) {
        matches.set(member.identityId!, [...(matches.get(member.identityId!) ?? []), match]);
      }
    }
    return matches;
  }

  private async mapMatches(
    auth: AuthDto,
    trees: { id: string; name: string }[],
    memberIds: string[],
  ): Promise<FamilyTreeMatchDto[]> {
    const names = new Map(trees.map((tree) => [tree.id, tree.name]));
    const members = await this.familyTreeRepository.getMembers(memberIds);
    const byId = new Map(members.map((member) => [member.id, member]));
    const profiles = await this.faceIdentityRepository.resolveMemberProfiles(
      auth.user.id,
      members.map((member) => member.identityId).filter((identityId) => identityId !== null),
    );
    return memberIds
      .map((memberId) => byId.get(memberId))
      .filter((member) => !!member && names.has(member.treeId))
      .map((member) => {
        const profile = member!.identityId ? profiles.get(member!.identityId) : undefined;
        return {
          treeId: member!.treeId,
          treeName: names.get(member!.treeId)!,
          memberId: member!.id,
          name: member!.name,
          born: member!.born,
          died: member!.died,
          ...(member!.portraitChecksum && { portraitVersion: member!.portraitChecksum.slice(0, 12) }),
          ...(profile && { profile: mapProfile(profile) }),
        };
      });
  }

  // ---------- helpers ----------

  private logSpace(spaceId: string, userId: string, type: SharedSpaceActivityType, treeId: string) {
    return this.sharedSpaceRepository.logActivity({ spaceId, userId, type, data: { treeId } });
  }

  private async inTransaction<T>(callback: (trx: Trx) => Promise<T>): Promise<T> {
    try {
      return await retryOnDeadlock(() => this.familyTreeRepository.transaction(callback));
    } catch (error) {
      if (error instanceof FamilyLockError) {
        throw new ConflictException('Something changed. Try again.');
      }
      if (error instanceof FamilyRuleError) {
        throw new BadRequestException(error.message);
      }
      if (error instanceof FamilyConflictError) {
        throw new ConflictException(error.message);
      }
      // Two requests inserting the same client-supplied id.
      if (isPostgresUniqueViolation(error)) {
        throw new BadRequestException(INVALID_OPERATION);
      }
      throw error;
    }
  }
}

/** Carries the code of a deadlock, so the transaction is tried again. */
class FamilyLockError extends Error {
  code = '40P01';
}

const RANK: Record<FamilyTreeRole, number> = {
  [FamilyTreeRole.Viewer]: 0,
  [FamilyTreeRole.Editor]: 1,
  [FamilyTreeRole.Owner]: 2,
};

const canEdit = (role: FamilyTreeRole | undefined) => role === FamilyTreeRole.Editor || role === FamilyTreeRole.Owner;

const isSpaceEditor = (role: string) => role === SharedSpaceRole.Editor || role === SharedSpaceRole.Owner;

const mapProfile = ({ person }: MemberProfile): FamilyTreeProfileDto => ({
  ...person.primaryProfile!,
  filterId: person.filterId,
  updatedAt: person.updatedAt,
});

type Dates = {
  born: string | null;
  died: string | null;
  bornApprox: boolean;
  diedApprox: boolean;
  isDeceased: boolean;
};
const datesOf = (row: Dates) => JSON.stringify([row.born, row.died, row.bornApprox, row.diedApprox, row.isDeceased]);

const collectReferences = (input: ChangeInput, index: number, operation: FamilyOperationDto) => {
  if (
    operation.profile &&
    (operation.type === FamilyOperationType.PersonAdd || operation.type === FamilyOperationType.PhotoLink)
  ) {
    input.profiles.set(index, operation.profile);
  }
  if (operation.type !== FamilyOperationType.Copy) {
    return;
  }

  if (!operation.sourceTreeId || !operation.sourceMemberId) {
    throw new BadRequestException('sourceTreeId and sourceMemberId are required');
  }
  input.sources.set(index, {
    treeId: operation.sourceTreeId,
    memberId: operation.sourceMemberId,
    link: operation.link === true,
  });
};

const portraitChange = (
  memberId: string,
  version: number | undefined,
  portrait: FamilyPortrait | null,
): ChangeInput => ({
  profiles: new Map(),
  sources: new Map(),
  touches: [],
  mutate: (graph) => {
    const member = graph.members.get(memberId);
    if (!member) {
      throw new FamilyConflictError('A person in this change is no longer in the tree');
    }
    if (version === undefined) {
      throw new FamilyRuleError('version is required');
    }
    if (member.version !== version) {
      throw new FamilyConflictError('Someone else changed this');
    }
    if (portrait) {
      graph.portraits.set(memberId, portrait);
    } else {
      graph.portraits.delete(memberId);
    }
    settlePlaceholder(graph, memberId);
  },
});

/** Photographs only: no SVG, PDF or other formats whose loaders do more than decode pixels. */
const PORTRAIT_FORMATS = new Set(['jpeg', 'png', 'webp', 'gif', 'heif', 'tiff']);
const toPortrait = async (file: Buffer) => {
  try {
    const { format } = await sharp(file).metadata();
    if (!format || !PORTRAIT_FORMATS.has(format)) {
      throw new Error('Unsupported format');
    }
    return await sharp(file, { failOn: 'error' })
      .rotate()
      .resize(PORTRAIT_SIZE, PORTRAIT_SIZE, { fit: 'cover', position: 'attention', withoutEnlargement: true })
      .flatten({ background: '#ffffff' })
      .jpeg({ quality: 82 })
      .toBuffer();
  } catch {
    throw new BadRequestException('The portrait is not an image Gallery can read');
  }
};
