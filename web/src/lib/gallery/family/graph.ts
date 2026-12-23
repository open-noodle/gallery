import {
  FamilyParentKind,
  type FamilyMemberResponseDto,
  type FamilyParentResponseDto,
  type FamilyPartnershipResponseDto,
  type FamilyTreeResponseDto,
} from '@immich/sdk';

/** A family tree indexed for reading (specs/2026-11-29-family-trees-design.md). */
export type FamilyGraph = {
  members: Map<string, FamilyMemberResponseDto>;
  partnerships: FamilyPartnershipResponseDto[];
  parents: FamilyParentResponseDto[];
  openingMemberId: string | null;
  parentsByChild: Map<string, FamilyParentResponseDto[]>;
  childrenByParent: Map<string, FamilyParentResponseDto[]>;
  partnershipsByMember: Map<string, FamilyPartnershipResponseDto[]>;
};

type GraphSource = Pick<FamilyTreeResponseDto, 'members' | 'partnerships' | 'parents'> & {
  openingMemberId?: string | null;
};

const push = <T>(map: Map<string, T[]>, key: string, value: T) => {
  const list = map.get(key);
  if (list) {
    list.push(value);
  } else {
    map.set(key, [value]);
  }
};

export const toFamilyGraph = (tree: GraphSource): FamilyGraph => {
  const graph: FamilyGraph = {
    // A linked person the tree has no name for goes by their name in the photos, for those who can see them there.
    members: new Map(
      tree.members.map((member) => [
        member.id,
        member.name === '' && member.profileName ? { ...member, name: member.profileName } : member,
      ]),
    ),
    partnerships: tree.partnerships,
    parents: tree.parents,
    openingMemberId: tree.openingMemberId ?? null,
    parentsByChild: new Map(),
    childrenByParent: new Map(),
    partnershipsByMember: new Map(),
  };
  for (const edge of tree.parents) {
    push(graph.parentsByChild, edge.childId, edge);
    push(graph.childrenByParent, edge.parentId, edge);
  }
  for (const edge of tree.partnerships) {
    push(graph.partnershipsByMember, edge.memberAId, edge);
    push(graph.partnershipsByMember, edge.memberBId, edge);
  }
  return graph;
};

export const parentsOf = (graph: FamilyGraph, id: string) => graph.parentsByChild.get(id) ?? [];
export const mainParentsOf = (graph: FamilyGraph, id: string) =>
  parentsOf(graph, id)
    .filter((edge) => edge.isMain)
    .map((edge) => edge.parentId);
export const extraParentsOf = (graph: FamilyGraph, id: string) => parentsOf(graph, id).filter((edge) => !edge.isMain);
export const childrenOf = (graph: FamilyGraph, id: string) => graph.childrenByParent.get(id) ?? [];
export const mainChildrenOf = (graph: FamilyGraph, id: string) => childrenOf(graph, id).filter((edge) => edge.isMain);
export const partnershipsOf = (graph: FamilyGraph, id: string) => graph.partnershipsByMember.get(id) ?? [];
export const otherPartner = (edge: FamilyPartnershipResponseDto, id: string) =>
  edge.memberAId === id ? edge.memberBId : edge.memberAId;
export const partnersOf = (graph: FamilyGraph, id: string) => [
  ...new Set(partnershipsOf(graph, id).map((edge) => otherPartner(edge, id))),
];

const ENDED = new Set<string>(['separated', 'divorced', 'widowed']);
export const isEnded = (edge: FamilyPartnershipResponseDto) => !!edge.endDate || ENDED.has(edge.status);

export const yearOf = (date: string | null | undefined) => (date ? Number(date.slice(0, 4)) : undefined);
export const firstName = (name: string) => name.trim().split(/\s+/, 1)[0] ?? '';
export const lastName = (name: string) => name.trim().split(/\s+/).at(-1) ?? '';
export const initials = (name: string) =>
  name
    .trim()
    .split(/\s+/)
    .filter(Boolean)
    .map((word) => [...word][0])
    .filter((_, index, all) => index === 0 || index === all.length - 1)
    .join('')
    .toUpperCase();

const reach = (start: string, next: (id: string) => string[]) => {
  const seen = new Set<string>();
  const queue = next(start);
  while (queue.length > 0) {
    const id = queue.pop()!;
    if (seen.has(id)) {
      continue;
    }

    seen.add(id);
    queue.push(...next(id));
  }
  return seen;
};

const isBloodKind = (kind: FamilyParentResponseDto['kind']) =>
  [null, FamilyParentKind.Birth, FamilyParentKind.Adoptive].includes(kind);

/** Ancestors through main parents only, or through birth, adoptive and unspecified ones. The server's two loop rules. */
export const mainAncestorsOf = (graph: FamilyGraph, id: string) => reach(id, (of) => mainParentsOf(graph, of));
export const bloodAncestorsOf = (graph: FamilyGraph, id: string) =>
  reach(id, (of) =>
    parentsOf(graph, of)
      .filter((edge) => isBloodKind(edge.kind))
      .map((edge) => edge.parentId),
  );

/** Whether making `parentId` a parent of `childId`, of unspecified kind, would make somebody their own ancestor. */
export const wouldLoop = (graph: FamilyGraph, childId: string, parentId: string, isMain: boolean) =>
  childId === parentId ||
  bloodAncestorsOf(graph, parentId).has(childId) ||
  (isMain && mainAncestorsOf(graph, parentId).has(childId));

export const isBloodRelatedInLine = (graph: FamilyGraph, a: string, b: string) =>
  bloodAncestorsOf(graph, a).has(b) || bloodAncestorsOf(graph, b).has(a);

/** Groups of people joined by partnerships and main parents, largest first. */
export const componentsOf = (graph: FamilyGraph): Set<string>[] => {
  const left = new Set(graph.members.keys());
  const groups: Set<string>[] = [];
  for (const start of graph.members.keys()) {
    if (!left.has(start)) {
      continue;
    }
    const group = reach(start, (id) => [
      ...mainParentsOf(graph, id),
      ...mainChildrenOf(graph, id).map((edge) => edge.childId),
      ...partnersOf(graph, id),
    ]);
    group.add(start);
    for (const id of group) {
      left.delete(id);
    }
    groups.push(group);
  }
  return [...groups].sort((a, b) => b.size - a.size);
};

export const topOf = (graph: FamilyGraph, id: string) => {
  let top = id;
  for (let parent = mainParentsOf(graph, top)[0]; parent; parent = mainParentsOf(graph, top)[0]) {
    top = parent;
  }
  return top;
};

/** Everybody drawn when the board follows the line of `root`: descendants, and whoever they had them with. */
export const lineOf = (graph: FamilyGraph, root: string) => {
  const line = new Set<string>();
  const queue = [root];
  while (queue.length > 0) {
    const id = queue.pop()!;
    if (line.has(id)) {
      continue;
    }
    line.add(id);
    for (const partner of partnersOf(graph, id)) {
      line.add(partner);
    }
    for (const { childId } of mainChildrenOf(graph, id)) {
      queue.push(childId);
      for (const parent of mainParentsOf(graph, childId)) {
        line.add(parent);
      }
    }
  }
  return line;
};

/** Whose line opens: the chosen member's, else the one that draws the most people. The same for everyone. */
export const openingRoot = (graph: FamilyGraph, group: Set<string>): string => {
  if (graph.openingMemberId && group.has(graph.openingMemberId)) {
    return topOf(graph, graph.openingMemberId);
  }
  const tops = [...group].filter((id) => mainParentsOf(graph, id).length === 0);
  const ranked = tops.map((id) => ({
    id,
    size: lineOf(graph, id).size,
    born: yearOf(graph.members.get(id)!.born) ?? Infinity,
  }));
  ranked.sort((a, b) => b.size - a.size || a.born - b.born || (a.id < b.id ? -1 : 1));
  return ranked[0].id;
};

/** A birth year to order siblings by, estimated from relatives when unknown. */
export const estimateBirth = (graph: FamilyGraph, id: string, seen = new Set<string>()): number => {
  const known = yearOf(graph.members.get(id)?.born);
  if (known !== undefined) {
    return known;
  }
  if (seen.has(id)) {
    return 1900;
  }
  seen.add(id);
  const parent = mainParentsOf(graph, id)[0];
  if (parent) {
    return estimateBirth(graph, parent, seen) + 28;
  }
  const child = mainChildrenOf(graph, id)[0]?.childId;
  return child ? estimateBirth(graph, child, seen) - 28 : 1900;
};
