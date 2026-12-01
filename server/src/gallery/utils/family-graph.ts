import { FamilyParentKind, FamilyPartnershipStatus } from 'src/gallery/enum.js';

/**
Family trees: the rules of one tree, without a database (specs/2026-11-29-family-trees-design.md). A batch of
operations is applied to a FamilyGraph in memory under the tree lock, validated as a whole, and written as the
difference from where it started.
*/

export const FAMILY_MEMBER_LIMIT = 5000;
export const FAMILY_TREES_PER_OWNER_LIMIT = 200;
export const FAMILY_PORTRAIT_LIMIT = 1000;
export const FAMILY_PARENT_LIMIT = 15_000;
export const FAMILY_PARTNERSHIP_LIMIT = 10_000;

export type FamilyMemberFacts = {
  name: string;
  isPlaceholder: boolean;
  born: string | null;
  died: string | null;
  bornApprox: boolean;
  diedApprox: boolean;
  isDeceased: boolean;
  notes: string;
};
export type FamilyMemberNode = FamilyMemberFacts & { id: string; version: number };
export type FamilyPartnershipEdge = {
  id: string;
  memberAId: string;
  memberBId: string;
  status: FamilyPartnershipStatus;
  startDate: string | null;
  endDate: string | null;
  createdById: string | null;
  version: number;
};
export type FamilyParentEdge = {
  childId: string;
  parentId: string;
  kind: FamilyParentKind | null;
  isMain: boolean;
  sortOrder: number;
  version: number;
};
export type FamilyPhotoLink = {
  identityId: string;
  linkedById: string | null;
  viaSpace: boolean;
  spaceId: string | null;
};
export type FamilyPortrait = { checksum: string; contentType: string; data?: Buffer };

export type FamilyGraph = {
  members: Map<string, FamilyMemberNode>;
  partnerships: Map<string, FamilyPartnershipEdge>;
  /** Keyed by parentKey(). */
  parents: Map<string, FamilyParentEdge>;
  photos: Map<string, FamilyPhotoLink>;
  portraits: Map<string, FamilyPortrait>;
  openingMemberId: string | null;
};

/** The batch breaks a rule: 400. */
export class FamilyRuleError extends Error {}
/** The batch refers to something gone, or that changed since the editor saw it: 409. */
export class FamilyConflictError extends Error {}

export const parentKey = (childId: string, parentId: string) => `${childId}:${parentId}`;

export const emptyFamilyGraph = (): FamilyGraph => ({
  members: new Map(),
  partnerships: new Map(),
  parents: new Map(),
  photos: new Map(),
  portraits: new Map(),
  openingMemberId: null,
});

const cloneMap = <T extends object>(map: Map<string, T>) =>
  new Map([...map].map(([key, value]) => [key, { ...value }]));

export const cloneFamilyGraph = (graph: FamilyGraph): FamilyGraph => ({
  members: cloneMap(graph.members),
  partnerships: cloneMap(graph.partnerships),
  parents: cloneMap(graph.parents),
  photos: cloneMap(graph.photos),
  portraits: cloneMap(graph.portraits),
  openingMemberId: graph.openingMemberId,
});

export const emptyFacts = (): FamilyMemberFacts => ({
  name: '',
  isPlaceholder: false,
  born: null,
  died: null,
  bornApprox: false,
  diedApprox: false,
  isDeceased: false,
  notes: '',
});

export const parentsOf = (graph: FamilyGraph, childId: string) =>
  graph.parents
    .values()
    .filter((edge) => edge.childId === childId)
    .toArray()
    .toSorted((a, b) => a.sortOrder - b.sortOrder);
export const mainParentsOf = (graph: FamilyGraph, childId: string) =>
  parentsOf(graph, childId).filter((edge) => edge.isMain);
export const childrenOf = (graph: FamilyGraph, parentId: string) =>
  graph.parents
    .values()
    .filter((edge) => edge.parentId === parentId)
    .toArray();
export const partnershipsOf = (graph: FamilyGraph, memberId: string) =>
  graph.partnerships
    .values()
    .filter((edge) => edge.memberAId === memberId || edge.memberBId === memberId)
    .toArray();

/** Removes a member and everything that hangs from it. */
export const dropMember = (graph: FamilyGraph, memberId: string) => {
  graph.members.delete(memberId);
  graph.photos.delete(memberId);
  graph.portraits.delete(memberId);
  for (const edge of partnershipsOf(graph, memberId)) {
    graph.partnerships.delete(edge.id);
  }
  for (const [key, edge] of graph.parents) {
    if (edge.childId === memberId || edge.parentId === memberId) {
      graph.parents.delete(key);
    }
  }
  if (graph.openingMemberId === memberId) {
    graph.openingMemberId = null;
  }
};

/** Makes a placeholder a real person once something about them is known. */
export const settlePlaceholder = (graph: FamilyGraph, memberId: string) => {
  const member = graph.members.get(memberId);
  if (!member?.isPlaceholder) {
    return;
  }
  const known =
    member.name !== '' ||
    member.notes !== '' ||
    member.born !== null ||
    member.died !== null ||
    member.isDeceased ||
    graph.photos.has(memberId) ||
    graph.portraits.has(memberId);
  if (known) {
    member.isPlaceholder = false;
  }
};

/** Removes placeholders nobody depends on any more, and those that frees in turn. */
export const removeSparePlaceholders = (graph: FamilyGraph) => {
  // Indexed once: a client can build a long chain of placeholders, and each removal frees the next.
  const parents = new Map<string, string[]>();
  const others = new Map<string, string[]>();
  const add = (index: Map<string, string[]>, id: string, value: string) => {
    const list = index.get(id);
    if (list) {
      list.push(value);
    } else {
      index.set(id, [value]);
    }
  };
  for (const [key, edge] of graph.parents) {
    add(parents, edge.childId, key);
    add(others, edge.parentId, key);
  }
  for (const edge of graph.partnerships.values()) {
    add(others, edge.memberAId, edge.id);
    add(others, edge.memberBId, edge.id);
  }

  const queue = graph.members.keys().toArray();
  for (let next = queue.pop(); next !== undefined; next = queue.pop()) {
    const member = graph.members.get(next);
    if (!member?.isPlaceholder || parents.get(next)?.some((key) => graph.parents.has(key))) {
      continue;
    }
    const keys = (others.get(next) ?? []).filter((key) => graph.parents.has(key) || graph.partnerships.has(key));
    if (keys.length > 1) {
      continue;
    }
    for (const key of keys) {
      const couple = graph.partnerships.get(key);
      const child = graph.parents.get(key)?.childId;
      queue.push(...(couple ? [couple.memberAId, couple.memberBId] : []), ...(child === undefined ? [] : [child]));
      graph.partnerships.delete(key);
      graph.parents.delete(key);
    }
    graph.members.delete(next);
    graph.photos.delete(next);
    graph.portraits.delete(next);
    if (graph.openingMemberId === next) {
      graph.openingMemberId = null;
    }
  }
};

const isBloodKind = (kind: FamilyParentKind | null) =>
  [null, FamilyParentKind.Birth, FamilyParentKind.Adoptive].includes(kind);

const ancestorsBy = (graph: FamilyGraph, follow: (edge: FamilyParentEdge) => boolean) => {
  const up = new Map<string, string[]>();
  for (const edge of graph.parents.values()) {
    if (follow(edge)) {
      up.set(edge.childId, [...(up.get(edge.childId) ?? []), edge.parentId]);
    }
  }
  return (memberId: string) => {
    const seen = new Set<string>();
    const queue = [...(up.get(memberId) ?? [])];
    while (queue.length > 0) {
      const next = queue.pop()!;
      if (seen.has(next)) {
        continue;
      }

      seen.add(next);
      queue.push(...(up.get(next) ?? []));
    }
    return seen;
  };
};

const hasLoop = (graph: FamilyGraph, follow: (edge: FamilyParentEdge) => boolean) => {
  const up = new Map<string, string[]>();
  for (const edge of graph.parents.values()) {
    if (follow(edge)) {
      up.set(edge.childId, [...(up.get(edge.childId) ?? []), edge.parentId]);
    }
  }
  const state = new Map<string, 'open' | 'done'>();
  for (const start of up.keys()) {
    const stack: { id: string; next: number }[] = [{ id: start, next: 0 }];
    while (stack.length > 0) {
      const frame = stack.at(-1)!;
      if (frame.next === 0) {
        if (state.get(frame.id) === 'done') {
          stack.pop();
          continue;
        }
        state.set(frame.id, 'open');
      }
      const parent = (up.get(frame.id) ?? [])[frame.next++];
      if (parent === undefined) {
        state.set(frame.id, 'done');
        stack.pop();
      } else if (state.get(parent) === 'open') {
        return true;
      } else if (!state.has(parent)) {
        stack.push({ id: parent, next: 0 });
      }
    }
  }
  return false;
};

const pairKey = (edge: FamilyPartnershipEdge) => [edge.memberAId, edge.memberBId].toSorted().join(':');

/** Throws FamilyRuleError when the graph is not a family tree. Runs on the result of a whole batch. */
export const assertFamilyRules = (graph: FamilyGraph) => {
  if (graph.members.size > FAMILY_MEMBER_LIMIT) {
    throw new FamilyRuleError(`A tree can have at most ${FAMILY_MEMBER_LIMIT} people`);
  }
  if (graph.portraits.size > FAMILY_PORTRAIT_LIMIT) {
    throw new FamilyRuleError(`A tree can have at most ${FAMILY_PORTRAIT_LIMIT} portraits`);
  }

  if (graph.parents.size > FAMILY_PARENT_LIMIT || graph.partnerships.size > FAMILY_PARTNERSHIP_LIMIT) {
    throw new FamilyRuleError('A tree has too many relationships');
  }

  const main = new Map<string, number>();
  for (const edge of graph.parents.values()) {
    if (edge.childId === edge.parentId) {
      throw new FamilyRuleError('A person cannot be their own parent');
    }
    if (edge.isMain) {
      main.set(edge.childId, (main.get(edge.childId) ?? 0) + 1);
    }
  }
  if (main.values().some((count) => count > 2)) {
    throw new FamilyRuleError('A person can have at most two main parents');
  }
  if (hasLoop(graph, (edge) => edge.isMain) || hasLoop(graph, (edge) => isBloodKind(edge.kind))) {
    throw new FamilyRuleError('A person cannot be their own ancestor');
  }

  const ancestors = ancestorsBy(graph, (edge) => isBloodKind(edge.kind));
  const checked = new Set<string>();
  const undated = new Set<string>();
  for (const edge of graph.partnerships.values()) {
    if (edge.memberAId === edge.memberBId) {
      throw new FamilyRuleError('A person cannot be their own partner');
    }
    const pair = pairKey(edge);
    // Couples repeat when they part and reunite; each pair is walked once.
    if (
      !checked.has(pair) &&
      (ancestors(edge.memberAId).has(edge.memberBId) || ancestors(edge.memberBId).has(edge.memberAId))
    ) {
      throw new FamilyRuleError('A parent and their descendant cannot be partners');
    }
    checked.add(pair);
    if (edge.startDate || edge.endDate) {
      continue;
    }

    if (undated.has(pair)) {
      throw new FamilyRuleError('These two people are already partners');
    }
    undated.add(pair);
  }
};

// ---------- difference ----------

export type FamilyRowChange<T> = { before: T | null; after: T | null };
export type FamilyGraphDiff = {
  members: Map<string, FamilyRowChange<FamilyMemberNode>>;
  partnerships: Map<string, FamilyRowChange<FamilyPartnershipEdge>>;
  parents: Map<string, FamilyRowChange<FamilyParentEdge>>;
  photos: Map<string, FamilyRowChange<FamilyPhotoLink>>;
  portraits: Map<string, FamilyRowChange<FamilyPortrait>>;
  opening: FamilyRowChange<string> | null;
};

const sameRow = (a: object, b: object, ignore: string[]) => {
  const strip = (row: object) =>
    JSON.stringify(
      Object.entries(row)
        .filter(([key]) => !ignore.includes(key))
        .toSorted(([m], [n]) => (m < n ? -1 : 1)),
    );
  return strip(a) === strip(b);
};

const diffMap = <T extends object>(before: Map<string, T>, after: Map<string, T>, ignore: string[] = ['version']) => {
  const changes = new Map<string, FamilyRowChange<T>>();
  for (const key of new Set([...before.keys(), ...after.keys()])) {
    const from = before.get(key) ?? null;
    const to = after.get(key) ?? null;
    if (!from || !to || !sameRow(from, to, ignore)) {
      changes.set(key, { before: from, after: to });
    }
  }
  return changes;
};

export const diffFamilyGraph = (before: FamilyGraph, after: FamilyGraph): FamilyGraphDiff => ({
  members: diffMap(before.members, after.members),
  partnerships: diffMap(before.partnerships, after.partnerships),
  parents: diffMap(before.parents, after.parents),
  // Who linked a photo is provenance: re-linking the same person is not a change.
  photos: diffMap(before.photos, after.photos, ['linkedById', 'viaSpace', 'spaceId']),
  portraits: diffMap(before.portraits, after.portraits, ['data', 'contentType']),
  opening:
    before.openingMemberId === after.openingMemberId
      ? null
      : { before: before.openingMemberId, after: after.openingMemberId },
});

export const isEmptyDiff = (diff: FamilyGraphDiff) =>
  !diff.opening &&
  [diff.members, diff.partnerships, diff.parents, diff.photos, diff.portraits].every((changes) => changes.size === 0);
