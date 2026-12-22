import { Insertable, Kysely, sql } from 'kysely';
import { InjectKysely } from 'nestjs-kysely';
import { personDisplayName } from 'src/gallery/utils/person-display-name.js';
import { DB } from 'src/schema/index.js';
import { FaceRepairDeclineTable } from 'src/schema/tables/face-repair-decline.table.js';

export interface PersonDeclineInput {
  personId: string;
  suspectedOwnerIds: string[];
}

export interface DeclineListRow {
  id: string;
  type: 'face' | 'person';
  assetFaceId: string | null;
  suspectedOwnerId: string | null;
  suspectedOwnerName: string | null;
  suspectedOwnerThumbnailFaceId: string | null;
  // The DTO boundary name. Under option M this IS the person_group id; the column is `personGroupId`
  // and is aliased on the way out, exactly as the sibling repositories do (`fpv.personGroupId as personId`).
  personId: string | null;
  personName: string | null;
  personThumbnailFaceId: string | null;
  createdAt: string;
}

export class FaceRepairDeclineRepository {
  constructor(@InjectKysely() private db: Kysely<DB>) {}

  // Insert face and/or person declines. Face rows are idempotent on the (assetFaceId, suspectedOwnerId) partial
  // unique index — re-declining the same face/owner is a no-op. Person rows are last-write-wins: the dashboard
  // always sends the person's current full suspected-owner set, so re-dismissing replaces the stored fingerprint.
  // Returns the number of rows actually inserted.
  async createClusterMutes(input: { persons?: PersonDeclineInput[]; declinedBy: string | null }): Promise<number> {
    const personRows = (input.persons ?? []).map((p) => ({
      type: 'person' as const,
      assetFaceId: null,
      suspectedOwnerId: null,
      personGroupId: p.personId,
      suspectedOwnerIds: p.suspectedOwnerIds as unknown as Insertable<FaceRepairDeclineTable>['suspectedOwnerIds'],
      declinedBy: input.declinedBy,
    }));
    if (personRows.length === 0) {
      return 0;
    }
    return this.db.transaction().execute(async (trx) => {
      let created = 0;
      if (personRows.length > 0) {
        const personGroupIds = (input.persons ?? []).map((p) => p.personId);
        // last-write-wins: a re-dismiss replaces the person's stored suspected-owner fingerprint
        await trx
          .deleteFrom('face_repair_decline')
          .where('type', '=', 'person')
          .where('personGroupId', 'in', personGroupIds)
          .execute();
        const inserted = await trx.insertInto('face_repair_decline').values(personRows).returning('id').execute();
        created += inserted.length;
      }
      return created;
    });
  }

  // Cluster mutes only. Face-level "this face is not that person" verdicts moved to the shared
  // `face_person_verdict` layer so BOTH face features can see them; this table now records only the
  // console-local "stop showing me this whole cluster" fingerprint, which is a UI queue concern rather than
  // a fact about a face. Scoped to the persons in play — never an unscoped read.
  // H6: chunked at 1000, matching removeClusterMutes below. face-assignment.service.ts calls this for every
  // suspected owner in a scan; minFaces is admin-settable, so a full-library scan can pass every flagged
  // face's suspected-owner person id — one id is one bind parameter, so an unchunked IN-list breaks at
  // Postgres's 65 535-parameter ceiling.
  async getClusterMuteMap(personGroupIds: string[]): Promise<Map<string, Set<string>>> {
    const mutedPersons = new Map<string, Set<string>>();
    if (personGroupIds.length === 0) {
      return mutedPersons;
    }
    for (let index = 0; index < personGroupIds.length; index += 1000) {
      const rows = await this.db
        .selectFrom('face_repair_decline')
        .select(['personGroupId', 'suspectedOwnerIds'])
        .where('type', '=', 'person')
        .where('personGroupId', 'in', personGroupIds.slice(index, index + 1000))
        .execute();
      for (const row of rows) {
        if (row.personGroupId) {
          mutedPersons.set(row.personGroupId, new Set(row.suspectedOwnerIds as unknown as string[]));
        }
      }
    }
    return mutedPersons;
  }

  async listDeclines(viewerId: string): Promise<DeclineListRow[]> {
    const rows = await this.db
      .selectFrom('face_repair_decline')
      .select(['id', 'type', 'assetFaceId', 'suspectedOwnerId', 'personGroupId', 'createdAt'])
      .where('type', '=', 'person')
      .orderBy('createdAt', 'desc')
      .execute();
    if (rows.length === 0) {
      return [];
    }
    const ids = [
      ...new Set(rows.flatMap((r) => [r.personGroupId, r.suspectedOwnerId].filter((x): x is string => x !== null))),
    ];
    const people =
      ids.length > 0
        ? await this.db
            .selectFrom('person')
            .select(['personGroupId as id', 'faceAssetId'])
            .select(sql<string | null>`${personDisplayName('person', viewerId)}`.as('name'))
            .where('personGroupId', 'in', ids)
            .execute()
        : [];
    const byId = new Map(people.map((p) => [p.id, p]));
    const nameOf = (id: string | null) => (id && byId.get(id)?.name ? byId.get(id)!.name! : null);
    const thumbOf = (id: string | null) => (id ? (byId.get(id)?.faceAssetId ?? null) : null);
    return rows.map((r) => ({
      id: r.id,
      type: r.type as 'face' | 'person',
      assetFaceId: r.assetFaceId,
      suspectedOwnerId: r.suspectedOwnerId,
      suspectedOwnerName: nameOf(r.suspectedOwnerId),
      suspectedOwnerThumbnailFaceId: thumbOf(r.suspectedOwnerId),
      personId: r.personGroupId,
      personName: nameOf(r.personGroupId),
      personThumbnailFaceId: thumbOf(r.personGroupId),
      createdAt: r.createdAt as unknown as string,
    }));
  }

  // Remove declines by row id and/or by face natural key. The declined-page "Undo" sends ids; the review
  // screen's in-place undecline sends faces (it knows the (assetFaceId, suspectedOwnerId) pair but not the
  // server-generated row id). Returns the total number of rows removed.
  //
  // F20: chunked at 1000, matching the idiom every other bulk face path in the sibling repositories uses.
  // The resolutions-remove DTO's clusterMuteIds is capped at MAX_RESOLVE_FACES (25 000) but a direct
  // caller is not bounded by the DTO at all — one id is one bind parameter, so an unchunked IN-list
  // breaks at Postgres's 65 535-parameter ceiling.
  async removeClusterMutes(input: { ids?: string[] }): Promise<number> {
    const ids = input.ids ?? [];
    if (ids.length === 0) {
      return 0;
    }
    let removed = 0;
    for (let index = 0; index < ids.length; index += 1000) {
      const chunk = ids.slice(index, index + 1000);
      const rows = await this.db
        .deleteFrom('face_repair_decline')
        .where('id', 'in', chunk)
        .where('type', '=', 'person')
        .returning('id')
        .execute();
      removed += rows.length;
    }
    return removed;
  }
}
