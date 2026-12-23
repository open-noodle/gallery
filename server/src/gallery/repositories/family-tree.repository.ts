import { Injectable } from '@nestjs/common';
import { Kysely, Transaction, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { columns } from 'src/database.js';
import { Chunked, DummyValue, GenerateSql } from 'src/decorators.js';
import { FamilyTreeRole, SharedSpaceRole } from 'src/gallery/enum.js';
import {
  FAMILY_UNDO_HOURS,
  FAMILY_UNDO_PER_TREE,
  type FamilyChangeInverse,
  type FamilyChangeTouched,
} from 'src/gallery/utils/family-change.js';
import {
  emptyFamilyGraph,
  parentKey,
  type FamilyGraph,
  type FamilyGraphDiff,
  type FamilyMemberNode,
  type FamilyPhotoLink,
  type FamilyPortrait,
} from 'src/gallery/utils/family-graph.js';
import { DB } from 'src/schema/index.js';

type Db = Kysely<DB> | Transaction<DB>;

export type FamilySyncRow = {
  id: string;
  memberId: string;
  otherMemberId: string;
  otherTreeId: string;
  linkedById: string;
};

const memberColumns = [
  'family_member.id',
  'family_member.name',
  'family_member.isPlaceholder',
  'family_member.born',
  'family_member.died',
  'family_member.bornApprox',
  'family_member.diedApprox',
  'family_member.isDeceased',
  'family_member.notes',
  'family_member.version',
] as const;

// Family trees (specs/2026-11-29-family-trees-design.md). Access is decided by getRoles; nothing here checks it.
@Injectable()
export class FamilyTreeRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  transaction<T>(callback: (trx: Transaction<DB>) => Promise<T>): Promise<T> {
    return this.db.transaction().execute(callback);
  }

  // ---------- access ----------

  /**
  The strongest role a user has on each tree, from the database on every call: owner, direct share, or the space role
  in a linked space. Without `treeIds`, every tree the user can open. A deleted user has none.
  */
  @GenerateSql({ params: [DummyValue.UUID, [DummyValue.UUID]] })
  async getRoles(userId: string, treeIds?: string[], db: Db = this.db): Promise<Map<string, FamilyTreeRole>> {
    if (treeIds && treeIds.length === 0) {
      return new Map();
    }
    const rows = await db
      .selectFrom('family_tree')
      .innerJoin('user', (join) => join.on('user.id', '=', userId).on('user.deletedAt', 'is', null))
      .leftJoin('family_tree_user', (join) =>
        join.onRef('family_tree_user.treeId', '=', 'family_tree.id').on('family_tree_user.userId', '=', userId),
      )
      .leftJoin('family_tree_space', 'family_tree_space.treeId', 'family_tree.id')
      .leftJoin('shared_space_member', (join) =>
        join
          .onRef('shared_space_member.spaceId', '=', 'family_tree_space.spaceId')
          .on('shared_space_member.userId', '=', userId),
      )
      .select(['family_tree.id', 'family_tree.ownerId', 'family_tree_user.role as directRole'])
      .select((eb) => eb.fn.agg<string[] | null>('array_agg', ['shared_space_member.role']).as('spaceRoles'))
      .$if(!!treeIds, (qb) => qb.where('family_tree.id', 'in', treeIds!))
      .where((eb) =>
        eb.or([
          eb('family_tree.ownerId', '=', userId),
          eb('family_tree_user.userId', 'is not', null),
          eb('shared_space_member.userId', 'is not', null),
        ]),
      )
      .groupBy(['family_tree.id', 'family_tree.ownerId', 'family_tree_user.role'])
      .execute();

    return new Map(
      rows.map((row) => {
        if (row.ownerId === userId) {
          return [row.id, FamilyTreeRole.Owner];
        }
        const canEdit =
          row.directRole === FamilyTreeRole.Editor ||
          (row.spaceRoles ?? []).some((role) => role === SharedSpaceRole.Editor || role === SharedSpaceRole.Owner);
        return [row.id, canEdit ? FamilyTreeRole.Editor : FamilyTreeRole.Viewer];
      }),
    );
  }

  getSpaceRole(spaceId: string, userId: string, db: Db = this.db) {
    return db
      .selectFrom('shared_space_member')
      .select('role')
      .where('spaceId', '=', spaceId)
      .where('userId', '=', userId)
      .executeTakeFirst();
  }

  /** The same, holding the membership until the transaction ends, so that leaving waits for what it decided. */
  lockSpaceRole(spaceId: string, userId: string, trx: Transaction<DB>) {
    return trx
      .selectFrom('shared_space_member')
      .select('role')
      .where('spaceId', '=', spaceId)
      .where('userId', '=', userId)
      .forShare()
      .executeTakeFirst();
  }

  // ---------- trees and sharing ----------

  getTrees(ids: string[], db: Db = this.db) {
    if (ids.length === 0) {
      return Promise.resolve([]);
    }
    return db
      .selectFrom('family_tree')
      .select(['id', 'name', 'ownerId', 'revision', 'createdAt'])
      .where('id', 'in', ids)
      .orderBy('name')
      .orderBy('id')
      .execute();
  }

  async countOwned(ownerId: string) {
    const { count } = await this.db
      .selectFrom('family_tree')
      .select((eb) => eb.fn.countAll<string>().as('count'))
      .where('ownerId', '=', ownerId)
      .executeTakeFirstOrThrow();
    return Number(count);
  }

  create(values: { name: string; ownerId: string }, db: Db = this.db) {
    return db.insertInto('family_tree').values(values).returning('id').executeTakeFirstOrThrow();
  }

  async rename(id: string, name: string) {
    await this.db.updateTable('family_tree').set({ name }).where('id', '=', id).execute();
  }

  async delete(id: string, db: Db = this.db) {
    await db.deleteFrom('family_tree').where('id', '=', id).execute();
  }

  @GenerateSql({ params: [[DummyValue.UUID]] })
  getSpaces(treeIds: string[], db: Db = this.db) {
    if (treeIds.length === 0) {
      return Promise.resolve([]);
    }
    return db
      .selectFrom('family_tree_space')
      .innerJoin('shared_space', 'shared_space.id', 'family_tree_space.spaceId')
      .select(['family_tree_space.treeId', 'shared_space.id', 'shared_space.name'])
      .where('family_tree_space.treeId', 'in', treeIds)
      .orderBy('shared_space.name')
      .orderBy('shared_space.id')
      .execute();
  }

  getMemberSpaceIds(userId: string) {
    return this.db.selectFrom('shared_space_member').select('spaceId').where('userId', '=', userId).execute();
  }

  @GenerateSql({ params: [[DummyValue.UUID]] })
  getUsers(treeIds: string[]) {
    if (treeIds.length === 0) {
      return Promise.resolve([]);
    }
    return this.db
      .selectFrom('family_tree_user')
      .innerJoin('user', 'user.id', 'family_tree_user.userId')
      .select(['family_tree_user.treeId', 'family_tree_user.role'])
      .select(columns.user)
      .select('user.id')
      .where('family_tree_user.treeId', 'in', treeIds)
      .where('user.deletedAt', 'is', null)
      .orderBy('user.name')
      .execute();
  }

  async shareWithUser(treeId: string, userId: string, role: FamilyTreeRole.Viewer | FamilyTreeRole.Editor) {
    await this.db
      .insertInto('family_tree_user')
      .values({ treeId, userId, role })
      .onConflict((oc) => oc.columns(['treeId', 'userId']).doUpdateSet({ role }))
      .execute();
  }

  async unshareWithUser(treeId: string, userId: string, db: Db = this.db) {
    const { numDeletedRows } = await db
      .deleteFrom('family_tree_user')
      .where('treeId', '=', treeId)
      .where('userId', '=', userId)
      .executeTakeFirst();
    return numDeletedRows > 0;
  }

  async linkSpace(treeId: string, spaceId: string, addedById: string, db: Db = this.db) {
    const { numInsertedOrUpdatedRows = 0n } = await db
      .insertInto('family_tree_space')
      .values({ treeId, spaceId, addedById })
      .onConflict((oc) => oc.columns(['treeId', 'spaceId']).doNothing())
      .executeTakeFirst();
    return numInsertedOrUpdatedRows > 0n;
  }

  async unlinkSpace(treeId: string, spaceId: string, db: Db = this.db) {
    const { numDeletedRows } = await db
      .deleteFrom('family_tree_space')
      .where('treeId', '=', treeId)
      .where('spaceId', '=', spaceId)
      .executeTakeFirst();
    return numDeletedRows > 0;
  }

  /** Trees their departing owner leaves behind in a space. */
  async unlinkOwnedFromSpace(spaceId: string, ownerId: string, db: Db): Promise<string[]> {
    const rows = await db
      .deleteFrom('family_tree_space')
      .where('spaceId', '=', spaceId)
      .where('treeId', 'in', (eb) => eb.selectFrom('family_tree').select('id').where('ownerId', '=', ownerId))
      .returning('treeId')
      .execute();
    return rows.map((row) => row.treeId);
  }

  async countInSpace(spaceId: string) {
    const { count } = await this.db
      .selectFrom('family_tree_space')
      .select((eb) => eb.fn.countAll<string>().as('count'))
      .where('spaceId', '=', spaceId)
      .executeTakeFirstOrThrow();
    return Number(count);
  }

  /** Names for a space's activity feed: only trees still linked to it. */
  getNamesInSpace(spaceId: string, treeIds: string[]) {
    if (treeIds.length === 0) {
      return Promise.resolve([]);
    }
    return this.db
      .selectFrom('family_tree_space')
      .innerJoin('family_tree', 'family_tree.id', 'family_tree_space.treeId')
      .select(['family_tree.id', 'family_tree.name'])
      .where('family_tree_space.spaceId', '=', spaceId)
      .where('family_tree.id', 'in', treeIds)
      .execute();
  }

  // ---------- locks ----------

  /** Keeps these identities from being merged away. False when one is already gone. */
  async lockIdentities(ids: string[], trx: Transaction<DB>): Promise<boolean> {
    const unique = [...new Set(ids)].toSorted();
    if (unique.length === 0) {
      return true;
    }
    const rows = await trx
      .selectFrom('face_identity')
      .select('id')
      .where('id', 'in', unique)
      .orderBy('id')
      .forKeyShare()
      .execute();
    return rows.length === unique.length;
  }

  async lockTrees(ids: string[], trx: Transaction<DB>): Promise<Set<string>> {
    const rows = await trx
      .selectFrom('family_tree')
      .select('id')
      .where('id', 'in', [...new Set(ids)].toSorted())
      .orderBy('id')
      .forUpdate()
      .execute();
    return new Set(rows.map((row) => row.id));
  }

  // ---------- graph ----------

  /** How many rows and named people each tree has, and the earliest year of birth. */
  async getSummaries(treeIds: string[]) {
    if (treeIds.length === 0) {
      return new Map<string, { members: number; people: number; since: string | null }>();
    }
    const rows = await this.db
      .selectFrom('family_member')
      .select((eb) => [
        'treeId',
        eb.fn.countAll<string>().as('members'),
        eb.fn.countAll<string>().filterWhere('isPlaceholder', '=', false).as('people'),
        sql<string | null>`min(left("born", 4)) filter (where not "isPlaceholder")`.as('since'),
      ])
      .where('treeId', 'in', treeIds)
      .groupBy('treeId')
      .execute();
    return new Map(
      rows.map((row) => [row.treeId, { members: Number(row.members), people: Number(row.people), since: row.since }]),
    );
  }

  async loadGraph(treeId: string, db: Db = this.db): Promise<FamilyGraph> {
    const graphs = await this.loadGraphs([treeId], db);
    return graphs.get(treeId)!;
  }

  async loadGraphs(treeIds: string[], db: Db = this.db): Promise<Map<string, FamilyGraph>> {
    const graphs = new Map(treeIds.map((id) => [id, emptyFamilyGraph()]));
    if (treeIds.length === 0) {
      return graphs;
    }
    const [members, partnerships, parents, photos, portraits, openings] = [
      await db
        .selectFrom('family_member')
        .select([...memberColumns, 'family_member.treeId'])
        .where('treeId', 'in', treeIds)
        .orderBy('id')
        .execute(),
      await db.selectFrom('family_partnership').selectAll().where('treeId', 'in', treeIds).orderBy('id').execute(),
      await db
        .selectFrom('family_parent')
        .selectAll()
        .where('treeId', 'in', treeIds)
        .orderBy('childId')
        .orderBy('sortOrder')
        .execute(),
      await db
        .selectFrom('family_member_photo')
        .innerJoin('family_member', 'family_member.id', 'family_member_photo.memberId')
        .select([
          'family_member.treeId',
          'family_member_photo.memberId',
          'family_member_photo.identityId',
          'family_member_photo.linkedById',
          'family_member_photo.viaSpace',
          'family_member_photo.spaceId',
        ])
        .where('family_member.treeId', 'in', treeIds)
        .where('family_member_photo.identityId', 'is not', null)
        .execute(),
      await db
        .selectFrom('family_member_portrait')
        .innerJoin('family_member', 'family_member.id', 'family_member_portrait.memberId')
        .select([
          'family_member.treeId',
          'family_member_portrait.memberId',
          'family_member_portrait.checksum',
          'family_member_portrait.contentType',
        ])
        .where('family_member.treeId', 'in', treeIds)
        .execute(),
      await db.selectFrom('family_tree_opening').selectAll().where('treeId', 'in', treeIds).execute(),
    ];

    for (const { treeId, ...member } of members) {
      graphs.get(treeId)!.members.set(member.id, member);
    }
    for (const { treeId, ...edge } of partnerships) {
      graphs.get(treeId)!.partnerships.set(edge.id, edge);
    }
    for (const { treeId, ...edge } of parents) {
      graphs.get(treeId)!.parents.set(parentKey(edge.childId, edge.parentId), edge);
    }
    for (const { treeId, memberId, identityId, ...scope } of photos) {
      graphs.get(treeId)!.photos.set(memberId, { identityId: identityId!, ...scope });
    }
    for (const { treeId, memberId, ...portrait } of portraits) {
      graphs.get(treeId)!.portraits.set(memberId, portrait);
    }
    for (const { treeId, memberId } of openings) {
      graphs.get(treeId)!.openingMemberId = memberId;
    }
    return graphs;
  }

  async bumpRevision(treeId: string, trx: Transaction<DB>): Promise<number> {
    const { revision } = await trx
      .updateTable('family_tree')
      .set((eb) => ({ revision: eb('revision', '+', 1) }))
      .where('id', '=', treeId)
      .returning('revision')
      .executeTakeFirstOrThrow();
    return revision;
  }

  /** Records ids as this tree's. False when another tree has ever used one: an id is never free again elsewhere. */
  async claimIds(treeId: string, ids: string[], trx: Transaction<DB>): Promise<boolean> {
    if (ids.length === 0) {
      return true;
    }
    await trx
      .insertInto('family_used_id')
      .values(ids.toSorted().map((id) => ({ id, treeId })))
      .onConflict((oc) => oc.column('id').doNothing())
      .execute();
    const foreign = await trx
      .selectFrom('family_used_id')
      .select('id')
      .where('id', 'in', ids)
      .where('treeId', '!=', treeId)
      .executeTakeFirst();
    return !foreign;
  }

  async writeDiff(treeId: string, diff: FamilyGraphDiff, revision: number, trx: Transaction<DB>) {
    const removedParents = diff.parents
      .values()
      .filter(({ after }) => !after)
      .toArray();
    for (const { before } of removedParents) {
      await trx
        .deleteFrom('family_parent')
        .where('treeId', '=', treeId)
        .where('childId', '=', before!.childId)
        .where('parentId', '=', before!.parentId)
        .execute();
    }
    const removedPartnerships = [...diff.partnerships].filter(([, { after }]) => !after).map(([id]) => id);
    if (removedPartnerships.length > 0) {
      await trx
        .deleteFrom('family_partnership')
        .where('treeId', '=', treeId)
        .where('id', 'in', removedPartnerships)
        .execute();
    }
    const removedMembers = [...diff.members].filter(([, { after }]) => !after).map(([id]) => id);
    if (removedMembers.length > 0) {
      await trx.deleteFrom('family_member').where('treeId', '=', treeId).where('id', 'in', removedMembers).execute();
    }

    for (const [id, { before, after }] of diff.members) {
      if (!after) {
        continue;
      }
      const { id: _, version: __, ...facts } = after;
      await (before
        ? trx
            .updateTable('family_member')
            .set({ ...facts, version: revision })
            .where('treeId', '=', treeId)
            .where('id', '=', id)
            .execute()
        : trx
            .insertInto('family_member')
            .values({ id, treeId, ...facts, version: revision })
            .execute());
    }
    for (const [memberId, { after }] of diff.photos) {
      if (removedMembers.includes(memberId)) {
        continue;
      }
      await this.setPhoto(memberId, after, trx);
    }
    for (const [memberId, { after }] of diff.portraits) {
      if (removedMembers.includes(memberId)) {
        continue;
      }
      await this.setPortrait(memberId, after, trx);
    }
    // A photo or portrait is part of its member, so the member's version moves with it.
    const touched = [...diff.photos.keys(), ...diff.portraits.keys()].filter(
      (id) => !removedMembers.includes(id) && !diff.members.has(id),
    );
    if (touched.length > 0) {
      await trx
        .updateTable('family_member')
        .set({ version: revision })
        .where('treeId', '=', treeId)
        .where('id', 'in', touched)
        .execute();
    }

    for (const [id, { before, after }] of diff.partnerships) {
      if (!after) {
        continue;
      }
      const { id: _, version: __, ...values } = after;
      await (before
        ? trx
            .updateTable('family_partnership')
            .set({ ...values, version: revision })
            .where('treeId', '=', treeId)
            .where('id', '=', id)
            .execute()
        : trx
            .insertInto('family_partnership')
            .values({ id, treeId, ...values, version: revision })
            .execute());
    }
    for (const { before, after } of diff.parents.values()) {
      if (!after) {
        continue;
      }
      const { childId, parentId, version: _, ...values } = after;
      await (before
        ? trx
            .updateTable('family_parent')
            .set({ ...values, version: revision })
            .where('treeId', '=', treeId)
            .where('childId', '=', childId)
            .where('parentId', '=', parentId)
            .execute()
        : trx
            .insertInto('family_parent')
            .values({ treeId, childId, parentId, ...values, version: revision })
            .execute());
    }

    if (!diff.opening) {
      return;
    }

    await trx.deleteFrom('family_tree_opening').where('treeId', '=', treeId).execute();
    if (diff.opening.after) {
      await trx.insertInto('family_tree_opening').values({ treeId, memberId: diff.opening.after }).execute();
    }
  }

  async setPhoto(memberId: string, photo: FamilyPhotoLink | null, trx: Transaction<DB>) {
    await trx.deleteFrom('family_member_photo').where('memberId', '=', memberId).execute();
    if (photo) {
      await trx
        .insertInto('family_member_photo')
        .values({ memberId, ...photo })
        .execute();
    }
  }

  async setPortrait(memberId: string, portrait: FamilyPortrait | null, trx: Transaction<DB>) {
    await trx.deleteFrom('family_member_portrait').where('memberId', '=', memberId).execute();
    if (portrait) {
      await trx
        .insertInto('family_member_portrait')
        .values({
          memberId,
          data: portrait.data!,
          contentType: portrait.contentType,
          checksum: portrait.checksum,
        })
        .execute();
    }
  }

  async setMemberFacts(
    memberId: string,
    facts: Partial<Omit<FamilyMemberNode, 'id' | 'version'>>,
    version: number,
    trx: Transaction<DB>,
  ) {
    await trx
      .updateTable('family_member')
      .set({ ...facts, version })
      .where('id', '=', memberId)
      .execute();
  }

  getPortrait(treeId: string, memberId: string, db: Db = this.db) {
    return db
      .selectFrom('family_member_portrait')
      .innerJoin('family_member', 'family_member.id', 'family_member_portrait.memberId')
      .select(['data', 'contentType', 'checksum'])
      .where('family_member.treeId', '=', treeId)
      .where('family_member.id', '=', memberId)
      .executeTakeFirst();
  }

  async getPortraitData(memberIds: string[], trx: Transaction<DB>): Promise<Map<string, FamilyPortrait>> {
    if (memberIds.length === 0) {
      return new Map();
    }
    const rows = await trx
      .selectFrom('family_member_portrait')
      .select(['memberId', 'data', 'contentType', 'checksum'])
      .where('memberId', 'in', memberIds)
      .execute();
    return new Map(rows.map(({ memberId, ...portrait }) => [memberId, portrait]));
  }

  async countPortraits(treeId: string, trx: Transaction<DB>) {
    const { count } = await trx
      .selectFrom('family_member_portrait')
      .innerJoin('family_member', 'family_member.id', 'family_member_portrait.memberId')
      .select((eb) => eb.fn.countAll<string>().as('count'))
      .where('family_member.treeId', '=', treeId)
      .executeTakeFirstOrThrow();
    return Number(count);
  }

  // ---------- agreements between trees ----------

  /** Every agreement of the members of a tree (or of these members), seen from their side. */
  async getSyncs(where: { treeId: string } | { memberIds: string[] }, db: Db = this.db): Promise<FamilySyncRow[]> {
    if ('memberIds' in where && where.memberIds.length === 0) {
      return [];
    }
    const sides: FamilySyncRow[] = [];
    for (const [mine, other] of [
      ['memberAId', 'memberBId'],
      ['memberBId', 'memberAId'],
    ] as const) {
      const rows = await db
        .selectFrom('family_member_sync')
        .innerJoin('family_member as mine', 'mine.id', `family_member_sync.${mine}`)
        .innerJoin('family_member as other', 'other.id', `family_member_sync.${other}`)
        .select([
          'family_member_sync.id',
          'mine.id as memberId',
          'other.id as otherMemberId',
          'other.treeId as otherTreeId',
          'family_member_sync.linkedById',
        ])
        .$if('treeId' in where, (qb) => qb.where('mine.treeId', '=', (where as { treeId: string }).treeId))
        .$if('memberIds' in where, (qb) => qb.where('mine.id', 'in', (where as { memberIds: string[] }).memberIds))
        .execute();
      sides.push(...rows);
    }
    return sides.toSorted((a, b) => a.id.localeCompare(b.id));
  }

  async addSync(memberId: string, otherMemberId: string, linkedById: string, trx: Transaction<DB>) {
    const [memberAId, memberBId] = [memberId, otherMemberId].toSorted();
    const row = await trx
      .insertInto('family_member_sync')
      .values({ memberAId, memberBId, linkedById })
      .onConflict((oc) => oc.columns(['memberAId', 'memberBId']).doUpdateSet({ linkedById }))
      .returning('id')
      .executeTakeFirstOrThrow();
    return row.id;
  }

  async deleteSyncs(ids: string[], db: Db = this.db) {
    if (ids.length > 0) {
      await db.deleteFrom('family_member_sync').where('id', 'in', ids).execute();
    }
  }

  getAllSyncs() {
    return this.db
      .selectFrom('family_member_sync')
      .innerJoin('family_member as a', 'a.id', 'family_member_sync.memberAId')
      .innerJoin('family_member as b', 'b.id', 'family_member_sync.memberBId')
      .select(['family_member_sync.id', 'family_member_sync.linkedById', 'a.treeId as treeAId', 'b.treeId as treeBId'])
      .execute();
  }

  getMembers(ids: string[], db: Db = this.db) {
    if (ids.length === 0) {
      return Promise.resolve([]);
    }
    return db
      .selectFrom('family_member')
      .leftJoin('family_member_photo', 'family_member_photo.memberId', 'family_member.id')
      .leftJoin('family_member_portrait', 'family_member_portrait.memberId', 'family_member.id')
      .select([...memberColumns, 'family_member.treeId'])
      .select([
        'family_member_photo.identityId',
        'family_member_photo.linkedById',
        'family_member_photo.viaSpace',
        'family_member_photo.spaceId',
        'family_member_portrait.checksum as portraitChecksum',
      ])
      .where('family_member.id', 'in', ids)
      .execute();
  }

  // ---------- undo ----------

  async addChange(
    values: {
      treeId: string;
      actorId: string;
      revision: number;
      inverse: FamilyChangeInverse;
      touched: FamilyChangeTouched;
      photos: Map<string, FamilyPhotoLink>;
      portraits: Map<string, FamilyPortrait>;
    },
    trx: Transaction<DB>,
  ) {
    const { photos, portraits, inverse, touched, ...row } = values;
    const { id } = await trx
      .insertInto('family_tree_change')
      .values({ ...row, inverse, touched })
      .returning('id')
      .executeTakeFirstOrThrow();
    for (const [memberId, photo] of photos) {
      await trx
        .insertInto('family_tree_change_photo')
        .values({ changeId: id, memberId, ...photo })
        .execute();
    }
    for (const [memberId, portrait] of portraits) {
      await trx
        .insertInto('family_tree_change_portrait')
        .values({
          changeId: id,
          memberId,
          data: portrait.data!,
          contentType: portrait.contentType,
          checksum: portrait.checksum,
        })
        .execute();
    }
    return id;
  }

  async getChange(id: string, treeId: string, actorId: string, db: Db) {
    const change = await db
      .selectFrom('family_tree_change')
      .select(['id', 'inverse', 'touched', 'revision'])
      .where('id', '=', id)
      .where('treeId', '=', treeId)
      .where('actorId', '=', actorId)
      .where('createdAt', '>', sql<Date>`now() - ${sql.lit(`${FAMILY_UNDO_HOURS} hours`)}::interval`)
      .executeTakeFirst();
    if (!change) {
      return;
    }
    const photos = await db.selectFrom('family_tree_change_photo').selectAll().where('changeId', '=', id).execute();
    const portraits = await db
      .selectFrom('family_tree_change_portrait')
      .selectAll()
      .where('changeId', '=', id)
      .execute();
    return {
      ...change,
      photos: new Map(
        photos.map(({ memberId, changeId: _, ...photo }): [string, FamilyPhotoLink] => [memberId, photo]),
      ),
      portraits: new Map(
        portraits.map(({ memberId, changeId: _, ...portrait }): [string, FamilyPortrait] => [memberId, portrait]),
      ),
    };
  }

  async deleteChange(id: string, db: Db) {
    await db.deleteFrom('family_tree_change').where('id', '=', id).execute();
  }

  async pruneChanges() {
    await this.db
      .deleteFrom('family_tree_change')
      .where('createdAt', '<', sql<Date>`now() - ${sql.lit(`${FAMILY_UNDO_HOURS} hours`)}::interval`)
      .execute();
    await sql`
      DELETE FROM family_tree_change
      USING (
        SELECT id, row_number() OVER (PARTITION BY "treeId" ORDER BY "createdAt" DESC, id) AS position
        FROM family_tree_change
      ) AS ranked
      WHERE ranked.id = family_tree_change.id
        AND ranked.position > ${FAMILY_UNDO_PER_TREE}
    `.execute(this.db);
  }

  // ---------- me, people, candidates ----------

  getSelf(userId: string) {
    return this.db.selectFrom('family_self').selectAll().where('userId', '=', userId).executeTakeFirst();
  }

  async setSelf(userId: string, self: { identityId: string; viaSpace: boolean; spaceId: string | null }, db: Db) {
    await db
      .insertInto('family_self')
      .values({ userId, ...self })
      .onConflict((oc) => oc.column('userId').doUpdateSet(self))
      .execute();
  }

  async clearSelf(userId: string) {
    await this.db.deleteFrom('family_self').where('userId', '=', userId).execute();
  }

  /** The identity behind a space person, for a member of that space. Null when it has none. */
  getSpacePersonIdentity(spaceId: string, personId: string, userId: string, db: Db = this.db) {
    return db
      .selectFrom('shared_space_person')
      .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space_person.spaceId')
      .select('shared_space_person.identityId')
      .where('shared_space_person.id', '=', personId)
      .where('shared_space_person.spaceId', '=', spaceId)
      .where('shared_space_member.userId', '=', userId)
      .executeTakeFirst();
  }

  /** The identity behind the caller's own person now, without making one. */
  getOwnPersonIdentity(personId: string, ownerId: string, db: Db) {
    return db
      .selectFrom('person_identity')
      .select('identityId')
      .where('personGroupId', '=', personId)
      .where('ownerId', '=', ownerId)
      .executeTakeFirst();
  }

  getOwnPerson(personId: string, ownerId: string) {
    return this.db
      .selectFrom('person')
      .select('personGroupId')
      .where('personGroupId', '=', personId)
      .where('ownerId', '=', ownerId)
      .executeTakeFirst();
  }

  /** Identities of people in spaces a tree is linked to and the caller belongs to, that space's first. */
  @GenerateSql({ params: [DummyValue.UUID, DummyValue.UUID, { limit: 100 }] })
  async getSpacePeopleIdentityIds(
    treeId: string,
    userId: string,
    options: { query?: string; spaceId?: string; limit: number },
  ): Promise<string[]> {
    const rows = await this.db
      .selectFrom('family_tree_space')
      .innerJoin('shared_space_member', (join) =>
        join
          .onRef('shared_space_member.spaceId', '=', 'family_tree_space.spaceId')
          .on('shared_space_member.userId', '=', userId),
      )
      .innerJoin('shared_space_person', 'shared_space_person.spaceId', 'family_tree_space.spaceId')
      .select('shared_space_person.identityId')
      .where('family_tree_space.treeId', '=', treeId)
      .where('shared_space_person.isHidden', '=', false)
      .where('shared_space_person.type', '=', 'person')
      .where('shared_space_person.identityId', 'is not', null)
      .$if(!!options.query, (qb) => qb.where('shared_space_person.name', 'ilike', `%${escapeLike(options.query!)}%`))
      .$if(!!options.spaceId, (qb) =>
        qb.orderBy(sql`"shared_space_person"."spaceId" = ${options.spaceId}::uuid`, 'desc'),
      )
      .orderBy(sql`nullif(btrim("shared_space_person"."name"), '') is null`)
      .orderBy('shared_space_person.assetCount', 'desc')
      .orderBy('shared_space_person.id')
      .limit(options.limit)
      .execute();
    return [...new Set(rows.map((row) => row.identityId!))];
  }

  /** People by name in these trees, for Copy or Link. */
  @GenerateSql({ params: [[DummyValue.UUID], { query: DummyValue.STRING, limit: 20 }] })
  searchMembers(treeIds: string[], options: { query: string; limit: number }) {
    if (treeIds.length === 0) {
      return Promise.resolve([]);
    }
    return this.db
      .selectFrom('family_member')
      .select(['id', 'treeId'])
      .where('treeId', 'in', treeIds)
      .where('isPlaceholder', '=', false)
      .where('name', 'ilike', `%${escapeLike(options.query)}%`)
      .orderBy('name')
      .orderBy('id')
      .limit(options.limit)
      .execute();
  }

  /** Members of these trees linked to these identities. */
  @Chunked({ paramIndex: 1 })
  getMembersByIdentity(treeIds: string[], identityIds: string[]) {
    if (treeIds.length === 0 || identityIds.length === 0) {
      return Promise.resolve([]);
    }
    return this.db
      .selectFrom('family_member_photo')
      .innerJoin('family_member', 'family_member.id', 'family_member_photo.memberId')
      .select(['family_member.id', 'family_member_photo.identityId'])
      .where('family_member.treeId', 'in', treeIds)
      .where('family_member_photo.identityId', 'in', identityIds)
      .execute();
  }

  // ---------- account deletion ----------

  getOwned(ownerId: string, db: Db) {
    return db.selectFrom('family_tree').select('id').where('ownerId', '=', ownerId).orderBy('id').forUpdate().execute();
  }

  getOwnerless() {
    return this.db.selectFrom('family_tree').select('id').where('ownerId', 'is', null).execute();
  }

  /**
  Who takes a tree over: only someone who could already edit it. Owners of a linked space that outlives the user, then
  its Editors, then direct editors, each earliest first.
  */
  async getSuccessor(treeId: string, leavingUserId: string | null, db: Db): Promise<string | undefined> {
    const spaceRoles = await db
      .selectFrom('family_tree_space')
      .innerJoin('shared_space', 'shared_space.id', 'family_tree_space.spaceId')
      .innerJoin('shared_space_member', 'shared_space_member.spaceId', 'shared_space.id')
      .innerJoin('user', 'user.id', 'shared_space_member.userId')
      .select(['shared_space_member.userId', 'shared_space_member.role'])
      .where('family_tree_space.treeId', '=', treeId)
      .where('shared_space_member.role', 'in', [SharedSpaceRole.Owner, SharedSpaceRole.Editor])
      .where('user.deletedAt', 'is', null)
      .$if(leavingUserId !== null, (qb) =>
        qb
          .where('shared_space.createdById', '!=', leavingUserId!)
          .where('shared_space_member.userId', '!=', leavingUserId!),
      )
      .orderBy('family_tree_space.createdAt')
      .orderBy('family_tree_space.spaceId')
      .orderBy('shared_space_member.joinedAt')
      .orderBy('shared_space_member.userId')
      .execute();
    for (const role of [SharedSpaceRole.Owner, SharedSpaceRole.Editor]) {
      const found = spaceRoles.find((row) => row.role === role);
      if (found) {
        return found.userId;
      }
    }
    const direct = await db
      .selectFrom('family_tree_user')
      .innerJoin('user', 'user.id', 'family_tree_user.userId')
      .select('family_tree_user.userId')
      .where('family_tree_user.treeId', '=', treeId)
      .where('family_tree_user.role', '=', FamilyTreeRole.Editor)
      .where('user.deletedAt', 'is', null)
      .$if(leavingUserId !== null, (qb) => qb.where('family_tree_user.userId', '!=', leavingUserId!))
      .orderBy('family_tree_user.createdAt')
      .orderBy('family_tree_user.userId')
      .executeTakeFirst();
    return direct?.userId;
  }

  /** Makes a user the owner, and unlinks spaces they are not a member of. Returns those. */
  async handOver(treeId: string, userId: string, db: Db): Promise<void> {
    await db.updateTable('family_tree').set({ ownerId: userId }).where('id', '=', treeId).execute();
    await db.deleteFrom('family_tree_user').where('treeId', '=', treeId).where('userId', '=', userId).execute();
    await db
      .deleteFrom('family_tree_space')
      .where('treeId', '=', treeId)
      .where('spaceId', 'not in', (eb) =>
        eb.selectFrom('shared_space_member').select('spaceId').where('userId', '=', userId),
      )
      .execute();
  }
}

const escapeLike = (value: string) => value.replaceAll(/[\\%_]/g, String.raw`\$&`);
