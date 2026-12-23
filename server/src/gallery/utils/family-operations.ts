import type { FamilyOperationDto } from 'src/gallery/dtos/family-tree.dto.js';
import { FamilyOperationType, FamilyPartnershipStatus } from 'src/gallery/enum.js';
import {
  FamilyConflictError,
  FamilyRuleError,
  childrenOf,
  dropMember,
  emptyFacts,
  mainParentsOf,
  parentKey,
  parentsOf,
  partnershipsOf,
  removeSparePlaceholders,
  settlePlaceholder,
  type FamilyGraph,
  type FamilyMemberFacts,
  type FamilyPhotoLink,
  type FamilyPortrait,
} from 'src/gallery/utils/family-graph.js';

// Applies a batch to a graph in memory. Everything that needs the database (profiles, copy sources) is resolved before
// and handed over by operation index. Rules about the whole graph are checked after, by assertFamilyRules.

export type FamilyCopySource = {
  facts: Omit<FamilyMemberFacts, 'notes' | 'isPlaceholder'>;
  photo?: FamilyPhotoLink;
  portrait?: FamilyPortrait;
};

export type FamilyOperationContext = {
  actorId: string;
  photos: Map<number, FamilyPhotoLink>;
  copies: Map<number, FamilyCopySource>;
  /** Filled in: copies to keep in step, and agreements to end. */
  links: { memberId: string; sourceMemberId: string }[];
  endedSyncIds: string[];
};

const FACT_KEYS = ['name', 'born', 'died', 'bornApprox', 'diedApprox', 'isDeceased', 'notes'] as const;

const factsOf = (operation: FamilyOperationDto): Partial<FamilyMemberFacts> =>
  Object.fromEntries(
    FACT_KEYS.filter((key) => operation[key] !== undefined).map((key) => [key, operation[key]]),
  ) as Partial<FamilyMemberFacts>;

const required = <T>(value: T | undefined, name: string): T => {
  if (value === undefined) {
    throw new FamilyRuleError(`${name} is required`);
  }
  return value;
};

export const applyFamilyOperations = (
  graph: FamilyGraph,
  operations: FamilyOperationDto[],
  context: FamilyOperationContext,
) => {
  const created = new Set<string>();

  const member = (id: string | undefined, name = 'memberId') => {
    const found = graph.members.get(required(id, name));
    if (!found) {
      throw new FamilyConflictError('A person in this change is no longer in the tree');
    }
    return found;
  };
  const seen = (row: { version: number }, key: string, version: number | undefined) => {
    if (created.has(key)) {
      return;
    }
    if (required(version, 'version') !== row.version) {
      throw new FamilyConflictError('Someone else changed this');
    }
  };
  const addMember = (operation: FamilyOperationDto, facts: FamilyMemberFacts) => {
    const id = required(operation.memberId, 'memberId');
    if (graph.members.has(id)) {
      throw new FamilyRuleError('Invalid operation');
    }
    graph.members.set(id, { id, ...facts, version: 0 });
    created.add(`member:${id}`);
    return id;
  };
  const parentEdge = (operation: FamilyOperationDto) => {
    const edge = graph.parents.get(
      parentKey(required(operation.memberId, 'memberId'), required(operation.otherMemberId, 'otherMemberId')),
    );
    if (!edge) {
      throw new FamilyConflictError('This parent is no longer recorded');
    }
    return edge;
  };
  const nextOrder = (childId: string) => Math.max(0, ...parentsOf(graph, childId).map((edge) => edge.sortOrder)) + 1;
  const addParent = (childId: string, parentId: string, isMain: boolean, kind: FamilyOperationDto['kind'] = null) => {
    const key = parentKey(childId, parentId);
    graph.parents.set(key, { childId, parentId, kind, isMain, sortOrder: nextOrder(childId), version: 0 });
    created.add(`parent:${key}`);
  };

  for (const [index, operation] of operations.entries()) {
    switch (operation.type) {
      case FamilyOperationType.PersonAdd: {
        const id = addMember(operation, { ...emptyFacts(), ...factsOf(operation) });
        const photo = context.photos.get(index);
        if (photo) {
          graph.photos.set(id, photo);
        }
        graph.members.get(id)!.isPlaceholder = operation.isPlaceholder === true;
        settlePlaceholder(graph, id);
        break;
      }

      case FamilyOperationType.PersonUpdate: {
        const row = member(operation.memberId);
        seen(row, `member:${row.id}`, operation.version);
        Object.assign(row, factsOf(operation));
        settlePlaceholder(graph, row.id);
        break;
      }

      case FamilyOperationType.PersonRemove: {
        const row = member(operation.memberId);
        seen(row, `member:${row.id}`, operation.version);
        if (operation.keepPlace) {
          Object.assign(row, emptyFacts(), { isPlaceholder: true });
          graph.photos.delete(row.id);
          graph.portraits.delete(row.id);
        } else {
          dropMember(graph, row.id);
        }
        break;
      }

      case FamilyOperationType.PlaceholderTake: {
        const row = member(operation.memberId);
        const place = member(operation.otherMemberId, 'otherMemberId');
        if (!place.isPlaceholder || row.id === place.id) {
          throw new FamilyRuleError('This is not an unknown person');
        }
        const hadParents = parentsOf(graph, row.id).length > 0;
        for (const edge of childrenOf(graph, place.id)) {
          graph.parents.delete(parentKey(edge.childId, place.id));
          const key = parentKey(edge.childId, row.id);
          if (graph.parents.has(key)) {
            continue;
          }

          graph.parents.set(key, { ...edge, parentId: row.id, version: 0 });
          created.add(`parent:${key}`);
        }
        for (const edge of parentsOf(graph, place.id)) {
          graph.parents.delete(parentKey(place.id, edge.parentId));
          if (hadParents) {
            continue;
          }
          const key = parentKey(row.id, edge.parentId);
          graph.parents.set(key, { ...edge, childId: row.id, version: 0 });
          created.add(`parent:${key}`);
        }
        for (const edge of partnershipsOf(graph, place.id)) {
          if (edge.memberAId === place.id) {
            edge.memberAId = row.id;
          } else {
            edge.memberBId = row.id;
          }
        }
        if (graph.openingMemberId === place.id) {
          graph.openingMemberId = row.id;
        }
        dropMember(graph, place.id);
        break;
      }

      case FamilyOperationType.PartnershipAdd: {
        const id = required(operation.partnershipId, 'partnershipId');
        if (graph.partnerships.has(id)) {
          throw new FamilyRuleError('Invalid operation');
        }
        graph.partnerships.set(id, {
          id,
          memberAId: member(operation.memberId).id,
          memberBId: member(operation.otherMemberId, 'otherMemberId').id,
          status: operation.status ?? FamilyPartnershipStatus.Partnered,
          startDate: operation.startDate ?? null,
          endDate: operation.endDate ?? null,
          createdById: context.actorId,
          version: 0,
        });
        created.add(`partnership:${id}`);
        break;
      }

      case FamilyOperationType.PartnershipUpdate:
      case FamilyOperationType.PartnershipRemove: {
        const edge = graph.partnerships.get(required(operation.partnershipId, 'partnershipId'));
        if (!edge) {
          throw new FamilyConflictError('This partnership is no longer recorded');
        }
        seen(edge, `partnership:${edge.id}`, operation.version);
        if (operation.type === FamilyOperationType.PartnershipRemove) {
          graph.partnerships.delete(edge.id);
          break;
        }
        edge.status = operation.status ?? edge.status;
        edge.startDate = operation.startDate === undefined ? edge.startDate : operation.startDate;
        edge.endDate = operation.endDate === undefined ? edge.endDate : operation.endDate;
        break;
      }

      case FamilyOperationType.ParentAdd: {
        const child = member(operation.memberId);
        const parent = member(operation.otherMemberId, 'otherMemberId');
        if (graph.parents.has(parentKey(child.id, parent.id))) {
          throw new FamilyRuleError('This parent is already recorded');
        }
        const isMain = operation.isMain ?? mainParentsOf(graph, child.id).length < 2;
        addParent(child.id, parent.id, isMain, operation.kind);
        break;
      }

      case FamilyOperationType.ParentUpdate: {
        const edge = parentEdge(operation);
        seen(edge, `parent:${parentKey(edge.childId, edge.parentId)}`, operation.version);
        edge.kind = operation.kind === undefined ? edge.kind : operation.kind;
        break;
      }

      case FamilyOperationType.ParentRemove: {
        const edge = parentEdge(operation);
        seen(edge, `parent:${parentKey(edge.childId, edge.parentId)}`, operation.version);
        graph.parents.delete(parentKey(edge.childId, edge.parentId));
        // The next parent takes the free place.
        if (edge.isMain) {
          const extra = parentsOf(graph, edge.childId).find((other) => !other.isMain);
          if (extra) {
            extra.isMain = true;
          }
        }
        break;
      }

      case FamilyOperationType.MainParentsSet: {
        const child = member(operation.memberId);
        const parentIds = [...new Set(required(operation.parentIds, 'parentIds'))];
        const expected = required(operation.expectedParentIds, 'expectedParentIds').toSorted();
        const current = mainParentsOf(graph, child.id).map((edge) => edge.parentId);
        if (current.toSorted().join(',') !== expected.join(',')) {
          throw new FamilyConflictError('Someone else changed these parents');
        }
        const replaced = current.filter((id) => !parentIds.includes(id));
        for (const parentId of replaced) {
          if (operation.keepReplaced) {
            graph.parents.get(parentKey(child.id, parentId))!.isMain = false;
          } else {
            graph.parents.delete(parentKey(child.id, parentId));
          }
        }
        for (const parentId of parentIds) {
          const edge = graph.parents.get(parentKey(child.id, member(parentId, 'parentIds').id));
          if (edge) {
            edge.isMain = true;
          } else {
            addParent(child.id, parentId, true);
          }
        }
        break;
      }

      case FamilyOperationType.OpeningSet: {
        graph.openingMemberId = operation.memberId === undefined ? null : member(operation.memberId).id;
        break;
      }

      case FamilyOperationType.PhotoLink: {
        const row = member(operation.memberId);
        seen(row, `member:${row.id}`, operation.version);
        graph.photos.set(row.id, required(context.photos.get(index), 'profile'));
        settlePlaceholder(graph, row.id);
        break;
      }

      case FamilyOperationType.PhotoUnlink: {
        const row = member(operation.memberId);
        seen(row, `member:${row.id}`, operation.version);
        graph.photos.delete(row.id);
        break;
      }

      case FamilyOperationType.Copy: {
        const source = required(context.copies.get(index), 'sourceMemberId');
        const id = addMember(operation, { ...emptyFacts(), ...source.facts });
        if (source.photo) {
          graph.photos.set(id, { ...source.photo });
        }
        if (source.portrait) {
          graph.portraits.set(id, { ...source.portrait });
        }
        if (operation.link) {
          context.links.push({ memberId: id, sourceMemberId: operation.sourceMemberId! });
        }
        break;
      }

      case FamilyOperationType.SyncRemove: {
        context.endedSyncIds.push(required(operation.syncId, 'syncId'));
        break;
      }
    }
  }

  removeSparePlaceholders(graph);
};
