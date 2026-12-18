import type {
  FamilyGraphDiff,
  FamilyMemberNode,
  FamilyParentEdge,
  FamilyPartnershipEdge,
} from 'src/gallery/utils/family-graph.js';

export const FAMILY_UNDO_HOURS = 24;
export const FAMILY_UNDO_PER_TREE = 200;

export const FAMILY_SHARED_FIELDS = ['name', 'dates', 'portrait', 'photo'] as const;
export type FamilySharedField = (typeof FAMILY_SHARED_FIELDS)[number];

/** A value written through an agreement, so undo can take it back where the other side still has it. */
export type FamilyCrossing = { syncId: string; fromMemberId: string; toMemberId: string; field: FamilySharedField };

/** The stored inverse of a change. Identity ids and portrait bytes are rows beside it, never in here. */
export type FamilyChangeInverse = {
  members: { id: string; before: FamilyMemberNode | null; after: FamilyMemberNode | null }[];
  partnerships: { id: string; before: FamilyPartnershipEdge | null; after: FamilyPartnershipEdge | null }[];
  parents: { key: string; before: FamilyParentEdge | null; after: FamilyParentEdge | null }[];
  opening: { before: string | null; after: string | null } | null;
  /** Members whose photo link or portrait changed; the previous value, if there was one, is in the side table. */
  photos: string[];
  portraits: { memberId: string; before: string | null; after: string | null }[];
  /** Agreements this change ended, to be offered again, and made, to be ended. */
  endedSyncs: { memberId: string; otherMemberId: string }[];
  madeSyncs: string[];
  crossings: FamilyCrossing[];
};

/** Row -> version this change left it at; null for a row it removed. */
export type FamilyChangeTouched = Record<string, number | null>;

const rows = <T>(changes: Map<string, { before: T | null; after: T | null }>) => [...changes];

/** Photo and portrait changes count as a change of their member, which carries the version. */
export const touchedRows = (diff: FamilyGraphDiff, revision: number): FamilyChangeTouched => {
  const touched: FamilyChangeTouched = {};
  for (const [id, { after }] of rows(diff.members)) {
    touched[`member:${id}`] = after ? revision : null;
  }
  for (const id of [...diff.photos.keys(), ...diff.portraits.keys()]) {
    touched[`member:${id}`] ??= diff.members.get(id)?.after === null ? null : revision;
  }
  for (const [id, { after }] of rows(diff.partnerships)) {
    touched[`partnership:${id}`] = after ? revision : null;
  }
  for (const [key, { after }] of rows(diff.parents)) {
    touched[`parent:${key}`] = after ? revision : null;
  }
  return touched;
};
