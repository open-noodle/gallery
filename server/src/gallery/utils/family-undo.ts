import type { FamilyChangeInverse, FamilyChangeTouched } from 'src/gallery/utils/family-change.js';
import {
  FamilyConflictError,
  childrenOf,
  dropMember,
  parentsOf,
  partnershipsOf,
  type FamilyGraph,
  type FamilyGraphDiff,
  type FamilyPhotoLink,
  type FamilyPortrait,
} from 'src/gallery/utils/family-graph.js';

/** What undo needs to know about a difference. */
export const inverseOf = (diff: FamilyGraphDiff): FamilyChangeInverse => ({
  members: [...diff.members].map(([id, change]) => ({ id, ...change })),
  partnerships: [...diff.partnerships].map(([id, change]) => ({ id, ...change })),
  parents: [...diff.parents].map(([key, change]) => ({ key, ...change })),
  opening: diff.opening,
  photos: diff.photos.keys().toArray(),
  portraits: [...diff.portraits].map(([memberId, { before, after }]) => ({
    memberId,
    before: before?.checksum ?? null,
    after: after?.checksum ?? null,
  })),
  endedSyncs: [],
  madeSyncs: [],
  crossings: [],
});

export const previousPhotos = (diff: FamilyGraphDiff) =>
  new Map(
    [...diff.photos]
      .filter(([, change]) => change.before)
      .map(([memberId, change]): [string, FamilyPhotoLink] => [memberId, change.before!]),
  );

/** Undo is refused when a row the change touched has changed since. */
export const assertUntouched = (graph: FamilyGraph, touched: FamilyChangeTouched) => {
  for (const [key, version] of Object.entries(touched)) {
    const [kind, ...rest] = key.split(':');
    const rowKey = rest.join(':');
    const rows = { member: graph.members, partnership: graph.partnerships, parent: graph.parents }[kind];
    const row = rows?.get(rowKey);
    if ((row?.version ?? null) !== version) {
      throw new FamilyConflictError('Something changed since');
    }
  }
};

/** Puts the rows of a change back, leaving everything else as it is now. */
export const restoreFamilyGraph = (
  graph: FamilyGraph,
  inverse: FamilyChangeInverse,
  photos: Map<string, FamilyPhotoLink>,
  portraits: Map<string, FamilyPortrait>,
) => {
  for (const { key, before } of inverse.parents) {
    if (!before) {
      graph.parents.delete(key);
    }
  }
  for (const { id, before } of inverse.partnerships) {
    if (!before) {
      graph.partnerships.delete(id);
    }
  }
  for (const { id, before } of inverse.members) {
    if (before) {
      graph.members.set(id, { ...before });
      continue;
    }
    // Somebody built on a person this change added: removing them would take that along.
    const attached = parentsOf(graph, id).length + childrenOf(graph, id).length + partnershipsOf(graph, id).length > 0;
    if (attached) {
      throw new FamilyConflictError('Something changed since');
    }
    dropMember(graph, id);
  }
  const requireMembers = (...ids: string[]) => {
    if (ids.some((id) => !graph.members.has(id))) {
      throw new FamilyConflictError('Something changed since');
    }
  };
  for (const { key, before } of inverse.parents) {
    if (!before) {
      continue;
    }

    requireMembers(before.childId, before.parentId);
    graph.parents.set(key, { ...before });
  }
  for (const { id, before } of inverse.partnerships) {
    if (!before) {
      continue;
    }

    requireMembers(before.memberAId, before.memberBId);
    graph.partnerships.set(id, { ...before });
  }
  for (const memberId of inverse.photos) {
    const photo = photos.get(memberId);
    if (photo && graph.members.has(memberId)) {
      graph.photos.set(memberId, photo);
    } else {
      graph.photos.delete(memberId);
    }
  }
  for (const { memberId, before } of inverse.portraits) {
    const portrait = portraits.get(memberId);
    if (before && portrait && graph.members.has(memberId)) {
      graph.portraits.set(memberId, portrait);
    } else {
      graph.portraits.delete(memberId);
    }
  }
  if (!inverse.opening || graph.openingMemberId !== inverse.opening.after) {
    return;
  }
  const { before } = inverse.opening;
  graph.openingMemberId = before && graph.members.has(before) ? before : null;
};
