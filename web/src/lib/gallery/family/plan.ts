import { FamilyOperationType as Op, type FamilyOperationDto, type ScopedPersonProfileRefDto } from '@immich/sdk';
import {
  firstName,
  isBloodRelatedInLine,
  isEnded,
  mainChildrenOf,
  mainParentsOf,
  otherPartner,
  parentsOf,
  partnersOf,
  partnershipsOf,
  wouldLoop,
  type FamilyGraph,
} from './graph.ts';

// What dropping a person on another means: the sentence that says so, and the operations, or why it cannot be.

export type RelationKind = 'partner' | 'parent' | 'child' | 'sibling';
export const RELATION_KINDS: RelationKind[] = ['parent', 'partner', 'child', 'sibling'];

/** Somebody being placed: already in the tree, or still to be added. */
export type Placing = { memberId: string; name: string; isNew: boolean };

export type Message = { key: string; values?: Record<string, string> };
export type FollowUp =
  | { type: 'second-parent'; memberId: string; childIds: string[] }
  | { type: 'other-parent'; childId: string; memberId: string; options: string[] }
  | { type: 'kind'; childId: string; parentId: string };
export type RelationPlan =
  { blocked: Message } | { say: Message; operations: FamilyOperationDto[]; followUp?: FollowUp; take?: boolean };

/** A version 4 UUID. `crypto.randomUUID` exists only on https and localhost, and many servers run on plain http. */
export const newId = (): string => {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  bytes[6] = (bytes[6] & 0x0f) | 0x40;
  bytes[8] = (bytes[8] & 0x3f) | 0x80;
  const hex = [...bytes].map((byte) => byte.toString(16).padStart(2, '0')).join('');
  return [hex.slice(0, 8), hex.slice(8, 12), hex.slice(12, 16), hex.slice(16, 20), hex.slice(20)].join('-');
};

export const isBlocked = (plan: RelationPlan): plan is { blocked: Message } => 'blocked' in plan;

/** Adds a person, in the shape a copy, a recognised person or only a name needs. */
export type NewPerson =
  | { type: 'name'; name: string }
  | { type: 'profile'; name: string; profile: ScopedPersonProfileRefDto; birthDate?: string | null }
  | { type: 'copy'; name: string; treeId: string; memberId: string; link: boolean };

export const addPersonOperation = (memberId: string, person: NewPerson): FamilyOperationDto => {
  switch (person.type) {
    case 'name': {
      return { type: Op.PersonAdd, memberId, name: person.name };
    }
    case 'profile': {
      return {
        type: Op.PersonAdd,
        memberId,
        name: person.name,
        profile: person.profile,
        ...(person.birthDate && { born: person.birthDate }),
      };
    }
    case 'copy': {
      return {
        type: Op.Copy,
        memberId,
        sourceTreeId: person.treeId,
        sourceMemberId: person.memberId,
        link: person.link,
      };
    }
  }
};

const parentAdd = (childId: string, parentId: string): FamilyOperationDto => ({
  type: Op.ParentAdd,
  memberId: childId,
  otherMemberId: parentId,
});

/** Children who have nobody but this person as a main parent. */
export const childrenWithoutSecondParent = (graph: FamilyGraph, id: string) =>
  mainChildrenOf(graph, id)
    .map((edge) => edge.childId)
    .filter((childId) => mainParentsOf(graph, childId).length === 1);

const label = (graph: FamilyGraph, id: string) => firstName(graph.members.get(id)?.name ?? '');

export const planRelations = (
  graph: FamilyGraph,
  placing: Placing,
  targetId: string,
): Record<RelationKind, RelationPlan> => {
  const target = graph.members.get(targetId)!;
  const person = firstName(placing.name);
  const values = { person, target: label(graph, targetId) };
  const { memberId, isNew } = placing;
  const ownMain = isNew ? [] : mainParentsOf(graph, memberId);
  const targetMain = mainParentsOf(graph, targetId);
  const isInLine = !isNew && isBloodRelatedInLine(graph, memberId, targetId);

  const child = (): RelationPlan => {
    const partners = partnersOf(graph, targetId);
    const lone = childrenWithoutSecondParent(graph, targetId);
    const current = partnershipsOf(graph, targetId)
      .filter((edge) => !isEnded(edge))
      .map((edge) => otherPartner(edge, targetId));
    const second = partners.length === 1 && lone.length === 0 ? partners[0] : [...new Set(current)].at(-1);
    const parents = second && second !== memberId ? [targetId, second] : [targetId];
    if (!isNew && parentsOf(graph, memberId).some((edge) => edge.parentId === targetId && edge.isMain)) {
      return { blocked: { key: 'family_drop_already_child', values } };
    }
    if (!isNew && partners.includes(memberId)) {
      return { blocked: { key: 'family_drop_are_partners', values } };
    }
    if (!isNew && parents.some((parentId) => wouldLoop(graph, memberId, parentId, true))) {
      return { blocked: { key: 'family_drop_target_descends', values } };
    }
    const names = parents.map((id) => label(graph, id)).filter(Boolean);
    const both = names.length > 1;
    const say: Message = {
      key:
        ownMain.length > 0
          ? both
            ? 'family_drop_move_child_of_two'
            : 'family_drop_move_child'
          : both
            ? 'family_drop_child_of_two'
            : 'family_drop_child',
      values: { ...values, target: names[0] ?? values.target, second: names[1] ?? '' },
    };
    const operations: FamilyOperationDto[] = isNew
      ? parents.map((parentId) => parentAdd(memberId, parentId))
      : [{ type: Op.MainParentsSet, memberId, parentIds: parents, expectedParentIds: ownMain }];
    const options = partners.filter((id) => id !== memberId);
    const asks = options.length > 1 || (options.length === 1 && lone.length > 0);
    return {
      say,
      operations,
      ...(asks && { followUp: { type: 'other-parent', childId: memberId, memberId: targetId, options } }),
    };
  };

  const parent = (): RelationPlan => {
    if (!isNew && parentsOf(graph, targetId).some((edge) => edge.parentId === memberId)) {
      return { blocked: { key: 'family_drop_already_parent', values } };
    }
    const isMain = targetMain.length < 2;
    if (!isNew && wouldLoop(graph, targetId, memberId, isMain)) {
      return { blocked: { key: 'family_drop_person_descends', values } };
    }
    return {
      say: { key: isMain ? 'family_drop_parent' : 'family_drop_another_parent', values },
      operations: [parentAdd(targetId, memberId)],
      ...(!isMain && { followUp: { type: 'kind', childId: targetId, parentId: memberId } }),
    };
  };

  const partner = (): RelationPlan => {
    if (target.isPlaceholder) {
      const children = mainChildrenOf(graph, targetId).map((edge) => edge.childId);
      const isRelated = isInLine || (!isNew && children.some((childId) => wouldLoop(graph, childId, memberId, true)));
      if (isRelated) {
        return { blocked: { key: 'family_drop_related_already', values } };
      }
      return {
        say: { key: 'family_drop_take', values },
        operations: [{ type: Op.PlaceholderTake, memberId, otherMemberId: targetId }],
        take: true,
      };
    }
    const undated = partnershipsOf(graph, targetId).some(
      (edge) => otherPartner(edge, targetId) === memberId && !edge.startDate && !edge.endDate,
    );
    if (!isNew && undated) {
      return { blocked: { key: 'family_drop_already_partners', values } };
    }
    if (isInLine) {
      return { blocked: { key: 'family_drop_in_line', values } };
    }
    const lone = childrenWithoutSecondParent(graph, targetId).filter((childId) => childId !== memberId);
    return {
      say: { key: 'family_drop_partner', values },
      operations: [{ type: Op.PartnershipAdd, partnershipId: newId(), memberId: targetId, otherMemberId: memberId }],
      ...(lone.length > 0 && { followUp: { type: 'second-parent', memberId, childIds: lone } }),
    };
  };

  const sibling = (): RelationPlan => {
    const isSame = ownMain.length > 0 && [...ownMain].sort().join(',') === [...targetMain].sort().join(',');
    if (isSame) {
      return { blocked: { key: 'family_drop_already_siblings', values } };
    }
    if (isInLine) {
      return { blocked: { key: 'family_drop_in_line', values } };
    }
    if (targetMain.length > 0) {
      if (!isNew && targetMain.some((parentId) => wouldLoop(graph, memberId, parentId, true))) {
        return { blocked: { key: 'family_drop_target_descends', values } };
      }
      return {
        say: { key: ownMain.length > 0 ? 'family_drop_move_sibling' : 'family_drop_sibling', values },
        operations: isNew
          ? targetMain.map((parentId) => parentAdd(memberId, parentId))
          : [{ type: Op.MainParentsSet, memberId, parentIds: targetMain, expectedParentIds: ownMain }],
      };
    }
    if (ownMain.length > 0) {
      if (ownMain.some((parentId) => wouldLoop(graph, targetId, parentId, true))) {
        return { blocked: { key: 'family_drop_person_descends', values } };
      }
      return {
        say: { key: 'family_drop_sibling', values },
        operations: ownMain.map((parentId) => parentAdd(targetId, parentId)),
      };
    }
    const placeholderId = newId();
    return {
      say: { key: 'family_drop_sibling', values },
      operations: [
        { type: Op.PersonAdd, memberId: placeholderId, isPlaceholder: true },
        parentAdd(targetId, placeholderId),
        parentAdd(memberId, placeholderId),
      ],
    };
  };

  return { partner: partner(), parent: parent(), child: child(), sibling: sibling() };
};

/** Where a pointer is on the drop menu around a person: on them, or which way. */
export const relationAt = (dx: number, dy: number, radius: number): RelationKind => {
  if (Math.hypot(dx, dy) < radius) {
    return 'partner';
  }
  if (Math.abs(dx) > Math.abs(dy)) {
    return 'sibling';
  }
  return dy < 0 ? 'parent' : 'child';
};

/** Whether removing somebody leaves the rest of their group in more than one piece. */
export const splitsTree = (graph: FamilyGraph, id: string): boolean => {
  const next = (of: string) =>
    [
      ...mainParentsOf(graph, of),
      ...mainChildrenOf(graph, of).map((edge) => edge.childId),
      ...partnersOf(graph, of),
    ].filter((other) => other !== id);
  const around = next(id);
  if (around.length < 2) {
    return false;
  }
  const seen = new Set<string>([around[0]]);
  const queue = [around[0]];
  while (queue.length > 0) {
    for (const other of next(queue.pop()!)) {
      if (seen.has(other)) {
        continue;
      }

      seen.add(other);
      queue.push(other);
    }
  }
  return around.some((other) => !seen.has(other));
};
