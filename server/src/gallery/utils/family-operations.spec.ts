/* eslint-disable unicorn/consistent-function-scoping -- helpers kept beside the tests that use them */
import type { FamilyOperationDto } from 'src/gallery/dtos/family-tree.dto.js';
import { FamilyParentKind, FamilyPartnershipStatus, FamilyOperationType as Op } from 'src/gallery/enum.js';
import { touchedRows } from 'src/gallery/utils/family-change.js';
import {
  FAMILY_PARENT_LIMIT,
  FAMILY_PARTNERSHIP_LIMIT,
  FamilyConflictError,
  FamilyRuleError,
  assertFamilyRules,
  cloneFamilyGraph,
  diffFamilyGraph,
  emptyFacts,
  emptyFamilyGraph,
  isEmptyDiff,
  mainParentsOf,
  parentKey,
  parentsOf,
  removeSparePlaceholders,
  settlePlaceholder,
  type FamilyGraph,
  type FamilyParentEdge,
  type FamilyPhotoLink,
  type FamilyPortrait,
} from 'src/gallery/utils/family-graph.js';
import { applyFamilyOperations, type FamilyOperationContext } from 'src/gallery/utils/family-operations.js';
import { assertUntouched, inverseOf, previousPhotos, restoreFamilyGraph } from 'src/gallery/utils/family-undo.js';

const context = (overrides: Partial<FamilyOperationContext> = {}): FamilyOperationContext => ({
  actorId: 'actor',
  photos: new Map(),
  copies: new Map(),
  links: [],
  endedSyncIds: [],
  ...overrides,
});

const apply = (graph: FamilyGraph, operations: FamilyOperationDto[]) => {
  const next = cloneFamilyGraph(graph);
  applyFamilyOperations(next, operations, context());
  assertFamilyRules(next);
  return next;
};

const person = (memberId: string, name = memberId): FamilyOperationDto => ({ type: Op.PersonAdd, memberId, name });
const parent = (memberId: string, otherMemberId: string, rest: Partial<FamilyOperationDto> = {}) => ({
  type: Op.ParentAdd,
  memberId,
  otherMemberId,
  ...rest,
});
const couple = (partnershipId: string, memberId: string, otherMemberId: string, rest = {}) => ({
  type: Op.PartnershipAdd,
  partnershipId,
  memberId,
  otherMemberId,
  ...rest,
});

/** theo + vera -> alex, juno; theo + lena -> nico */
const family = () =>
  apply(emptyFamilyGraph(), [
    ...['theo', 'vera', 'lena', 'alex', 'juno', 'nico'].map((id) => person(id)),
    couple('tv', 'theo', 'vera', { startDate: '1977', endDate: '1985', status: FamilyPartnershipStatus.Divorced }),
    couple('tl', 'theo', 'lena', { startDate: '1988' }),
    parent('alex', 'theo'),
    parent('alex', 'vera'),
    parent('juno', 'theo'),
    parent('juno', 'vera'),
    parent('nico', 'theo'),
    parent('nico', 'lena'),
  ]);

const mains = (graph: FamilyGraph, id: string) =>
  mainParentsOf(graph, id)
    .map((edge) => edge.parentId)
    .toSorted();

describe('limits', () => {
  const placeholder = (id: string) => ({ ...emptyFacts(), id, isPlaceholder: true, version: 0 });

  it('frees a long chain of placeholders without scanning the graph for each', () => {
    const graph = emptyFamilyGraph();
    const count = 5000;
    // Sorted against the order in which they are freed.
    for (let index = count - 1; index >= 0; index--) {
      const id = `p${index}`;
      graph.members.set(id, placeholder(id));
      if (index === 0) {
        continue;
      }
      const edge = { childId: id, parentId: `p${index - 1}`, kind: null, isMain: true, sortOrder: 0, version: 0 };
      graph.parents.set(parentKey(id, edge.parentId), edge as never);
    }
    const start = performance.now();
    removeSparePlaceholders(graph);
    expect(graph.members.size).toBe(0);
    expect(graph.parents.size).toBe(0);
    expect(performance.now() - start).toBeLessThan(2000);
  });

  it('keeps a placeholder that joins two people, and one that has a parent', () => {
    const graph = apply(emptyFamilyGraph(), [person('a'), person('b'), person('c')]);
    graph.members.set('joins', placeholder('joins'));
    graph.members.set('below', placeholder('below'));
    for (const [childId, parentId] of [
      ['a', 'joins'],
      ['b', 'joins'],
      ['below', 'c'],
    ]) {
      const edge = { childId, parentId, kind: null, isMain: true, sortOrder: 0, version: 0 };
      graph.parents.set(parentKey(childId, parentId), edge as never);
    }
    removeSparePlaceholders(graph);
    expect(graph.members.keys().toArray()).toEqual(expect.arrayContaining(['joins', 'below']));
  });

  it('refuses more relationships than a tree may have', () => {
    const tooManyParents = emptyFamilyGraph();
    for (let index = 0; index <= FAMILY_PARENT_LIMIT; index++) {
      tooManyParents.parents.set(String(index), { childId: `c${index}`, parentId: 'p', isMain: false } as never);
    }
    expect(() => assertFamilyRules(tooManyParents)).toThrow('A tree has too many relationships');

    const tooManyCouples = emptyFamilyGraph();
    for (let index = 0; index <= FAMILY_PARTNERSHIP_LIMIT; index++) {
      tooManyCouples.partnerships.set(String(index), { id: String(index), memberAId: 'a', memberBId: 'b' } as never);
    }
    expect(() => assertFamilyRules(tooManyCouples)).toThrow('A tree has too many relationships');
  });
});

describe('family operations', () => {
  describe('people', () => {
    it('adds someone known only by name', () => {
      const graph = apply(emptyFamilyGraph(), [{ ...person('pieter', 'Pieter'), born: '1791', bornApprox: true }]);
      expect(graph.members.get('pieter')).toMatchObject({ name: 'Pieter', born: '1791', isPlaceholder: false });
    });

    it('adds an unnamed person, who is not a placeholder', () => {
      const graph = apply(emptyFamilyGraph(), [{ type: Op.PersonAdd, memberId: 'a' }]);
      expect(graph.members.get('a')).toMatchObject({ name: '', isPlaceholder: false });
    });

    it('refuses an id already in the tree', () => {
      expect(() => apply(family(), [person('theo')])).toThrow(FamilyRuleError);
    });

    it('refuses an update or removal of a version the editor did not see', () => {
      const graph = family();
      graph.members.get('theo')!.version = 4;
      for (const type of [Op.PersonUpdate, Op.PersonRemove, Op.PhotoUnlink]) {
        expect(() => apply(graph, [{ type, memberId: 'theo', version: 3 }])).toThrow(FamilyConflictError);
        expect(() => apply(graph, [{ type, memberId: 'theo' }])).toThrow('version is required');
      }
      expect(
        apply(graph, [{ type: Op.PersonUpdate, memberId: 'theo', version: 4, name: 'T' }]).members.get('theo')!.name,
      ).toBe('T');
    });

    it('refuses to change someone who is gone', () => {
      expect(() => apply(family(), [{ type: Op.PersonUpdate, memberId: 'x', version: 0 }])).toThrow(
        FamilyConflictError,
      );
    });

    it('removes a person with their relationships', () => {
      const graph = apply(family(), [{ type: Op.PersonRemove, memberId: 'lena', version: 0 }]);
      expect(graph.members.has('lena')).toBe(false);
      expect(graph.partnerships.has('tl')).toBe(false);
      expect(mains(graph, 'nico')).toEqual(['theo']);
    });

    it('keeps the place of a person who is removed', () => {
      const start = family();
      start.photos.set('theo', { identityId: 'i', linkedById: 'u', viaSpace: false, spaceId: null });
      start.portraits.set('theo', { checksum: 'c', contentType: 'image/jpeg' });
      const graph = apply(start, [{ type: Op.PersonRemove, memberId: 'theo', version: 0, keepPlace: true }]);
      expect(graph.members.get('theo')).toEqual({ id: 'theo', version: 0, ...emptyFacts(), isPlaceholder: true });
      expect(graph.photos.has('theo') || graph.portraits.has('theo')).toBe(false);
      expect(mains(graph, 'alex')).toEqual(['theo', 'vera']);
    });
  });

  describe('placeholders', () => {
    const siblings = () =>
      apply(emptyFamilyGraph(), [
        person('a'),
        person('b'),
        { type: Op.PersonAdd, memberId: 'unknown', isPlaceholder: true },
        parent('a', 'unknown'),
        parent('b', 'unknown'),
      ]);

    it('joins siblings with no recorded parent', () => {
      expect(siblings().members.get('unknown')!.isPlaceholder).toBe(true);
    });

    it('goes when fewer than two people depend on it', () => {
      const graph = apply(siblings(), [{ type: Op.PersonRemove, memberId: 'b', version: 0 }]);
      expect(graph.members.keys().toArray()).toEqual(['a']);
      expect(graph.parents.size).toBe(0);
    });

    it('stays while it has parents of its own', () => {
      const graph = apply(siblings(), [
        person('gran'),
        parent('unknown', 'gran'),
        { type: Op.PersonRemove, memberId: 'b', version: 0 },
      ]);
      expect(graph.members.has('unknown')).toBe(true);
    });

    it.each([{ name: 'Ada' }, { born: '1890' }, { died: '1950' }, { isDeceased: true }, { notes: 'Came by ship' }])(
      'becomes a real person with %j',
      (facts) => {
        const graph = apply(siblings(), [{ type: Op.PersonUpdate, memberId: 'unknown', version: 0, ...facts }]);
        expect(graph.members.get('unknown')!.isPlaceholder).toBe(false);
      },
    );

    it('is taken by a person, who gets its children, partners and parents', () => {
      const graph = apply(siblings(), [
        person('ada'),
        person('gran'),
        person('tom'),
        parent('unknown', 'gran'),
        couple('ut', 'unknown', 'tom'),
        { type: Op.OpeningSet, memberId: 'unknown' },
        { type: Op.PlaceholderTake, memberId: 'ada', otherMemberId: 'unknown' },
      ]);
      expect(graph.members.has('unknown')).toBe(false);
      expect(mains(graph, 'a')).toEqual(['ada']);
      expect(mains(graph, 'b')).toEqual(['ada']);
      expect(mains(graph, 'ada')).toEqual(['gran']);
      expect(graph.partnerships.get('ut')!.memberAId).toBe('ada');
      expect(graph.openingMemberId).toBe('ada');
    });

    it('cannot be taken by one of its children, and a named person cannot be taken', () => {
      expect(() =>
        apply(siblings(), [{ type: Op.PlaceholderTake, memberId: 'a', otherMemberId: 'unknown' }]),
      ).toThrow();
      expect(() => apply(family(), [{ type: Op.PlaceholderTake, memberId: 'juno', otherMemberId: 'theo' }])).toThrow(
        FamilyRuleError,
      );
    });
  });

  describe('parents', () => {
    it('allows any number, two of them main', () => {
      const graph = apply(family(), [
        parent('alex', 'lena', { kind: FamilyParentKind.Adoptive }),
        person('guardian'),
        parent('alex', 'guardian', { kind: FamilyParentKind.Guardian }),
      ]);
      expect(mains(graph, 'alex')).toEqual(['theo', 'vera']);
      expect(parentsOf(graph, 'alex')).toHaveLength(4);
      expect(() => apply(family(), [parent('alex', 'lena', { isMain: true })])).toThrow('two main parents');
    });

    it('refuses the same parent twice and yourself', () => {
      expect(() => apply(family(), [parent('alex', 'theo')])).toThrow(FamilyRuleError);
      expect(() => apply(family(), [parent('alex', 'alex')])).toThrow(FamilyRuleError);
    });

    it.each([null, FamilyParentKind.Birth, FamilyParentKind.Adoptive, FamilyParentKind.Step])(
      'refuses being your own ancestor through a main parent of kind %s',
      (kind) => expect(() => apply(family(), [parent('theo', 'alex', { kind, isMain: true })])).toThrow('own ancestor'),
    );

    it('refuses a loop through extra birth, adoptive or unspecified parents', () => {
      for (const kind of [null, FamilyParentKind.Birth, FamilyParentKind.Adoptive]) {
        expect(() => apply(family(), [parent('theo', 'alex', { kind, isMain: false })])).toThrow('own ancestor');
      }
    });

    it('tolerates a loop through extra step, foster and guardian parents', () => {
      for (const kind of [FamilyParentKind.Step, FamilyParentKind.Foster, FamilyParentKind.Guardian]) {
        expect(() => apply(family(), [parent('theo', 'alex', { kind, isMain: false })])).not.toThrow();
      }
    });

    it('refuses a long loop', () => {
      const ids = Array.from({ length: 60 }, (_, index) => `p${index}`);
      const chain = apply(emptyFamilyGraph(), [
        ...ids.map((id) => person(id)),
        ...ids.slice(1).map((id, index) => parent(id, ids[index])),
      ]);
      expect(() => apply(chain, [parent('p0', 'p59')])).toThrow('own ancestor');
    });

    it('promotes the next parent when a main one is removed', () => {
      const graph = apply(family(), [
        parent('alex', 'lena', { kind: FamilyParentKind.Step }),
        { type: Op.ParentRemove, memberId: 'alex', otherMemberId: 'vera', version: 0 },
      ]);
      expect(mains(graph, 'alex')).toEqual(['lena', 'theo']);
      expect(graph.parents.get(parentKey('alex', 'lena'))!.kind).toBe(FamilyParentKind.Step);
    });

    it('moves a child to other parents, and keeps replaced ones as extra when asked', () => {
      const set = { type: Op.MainParentsSet, memberId: 'alex', expectedParentIds: ['vera', 'theo'] };
      const moved = apply(family(), [{ ...set, parentIds: ['theo', 'lena'] }]);
      expect(mains(moved, 'alex')).toEqual(['lena', 'theo']);
      expect(parentsOf(moved, 'alex')).toHaveLength(2);

      const kept = apply(family(), [{ ...set, parentIds: ['theo', 'lena'], keepReplaced: true }]);
      expect(mains(kept, 'alex')).toEqual(['lena', 'theo']);
      expect(kept.parents.get(parentKey('alex', 'vera'))!.isMain).toBe(false);
    });

    it('refuses to move a child whose parents changed', () => {
      expect(() =>
        apply(family(), [
          { type: Op.MainParentsSet, memberId: 'alex', expectedParentIds: ['theo'], parentIds: ['lena'] },
        ]),
      ).toThrow(FamilyConflictError);
    });
  });

  describe('partnerships', () => {
    it('allows remarriage to the same person, with dates', () => {
      expect(() => apply(family(), [couple('tv2', 'vera', 'theo', { startDate: '1990' })])).not.toThrow();
    });

    it('refuses a second undated one in either order, also when an edit clears dates', () => {
      const graph = apply(family(), [couple('x', 'theo', 'alex2'), person('alex2')].toReversed());
      expect(() => apply(graph, [couple('y', 'alex2', 'theo')])).toThrow('already partners');
      const dated = apply(graph, [couple('y', 'alex2', 'theo', { startDate: '1999' })]);
      expect(() =>
        apply(dated, [{ type: Op.PartnershipUpdate, partnershipId: 'y', version: 0, startDate: null }]),
      ).toThrow('already partners');
    });

    it('refuses yourself, an ancestor and a descendant, but not a former step-parent', () => {
      expect(() => apply(family(), [couple('x', 'theo', 'theo')])).toThrow(FamilyRuleError);
      expect(() => apply(family(), [couple('x', 'theo', 'alex')])).toThrow('descendant');
      expect(() => apply(family(), [couple('x', 'alex', 'theo')])).toThrow('descendant');
      const step = apply(family(), [parent('alex', 'lena', { kind: FamilyParentKind.Step })]);
      expect(() => apply(step, [couple('x', 'alex', 'lena')])).not.toThrow();
    });
  });

  it('reports nothing changed', () => {
    const graph = family();
    expect(isEmptyDiff(diffFamilyGraph(graph, cloneFamilyGraph(graph)))).toBe(true);
  });

  describe('undo', () => {
    // A small deterministic generator, so a failure names its seed.
    const random = (seed: number) => () => {
      seed = (seed * 1_664_525 + 1_013_904_223) % 4_294_967_296;
      return seed / 4_294_967_296;
    };
    const kinds = [null, ...Object.values(FamilyParentKind)];

    const randomBatch = (graph: FamilyGraph, next: () => number, tag: string): FamilyOperationDto[] => {
      const ids = graph.members.keys().toArray();
      const pick = <T>(list: T[]) => list[Math.floor(next() * list.length)];
      const version = (id: string) => graph.members.get(id)!.version;
      return Array.from({ length: 1 + Math.floor(next() * 4) }, (_, index): FamilyOperationDto => {
        const a = pick(ids);
        const b = pick(ids);
        switch (Math.floor(next() * 15)) {
          case 0: {
            return person(`${tag}-${index}`);
          }
          case 1: {
            return { type: Op.PersonAdd, memberId: `${tag}-${index}`, isPlaceholder: true };
          }
          case 2: {
            return { type: Op.PersonUpdate, memberId: a, version: version(a), name: tag, born: '1900' };
          }
          case 3: {
            return { type: Op.PersonRemove, memberId: a, version: version(a), keepPlace: next() > 0.5 };
          }
          case 4:
          case 5: {
            return parent(a, b, { kind: pick(kinds), isMain: next() > 0.7 ? false : undefined });
          }
          case 6: {
            return couple(`${tag}-c${index}`, a, b, next() > 0.5 ? { startDate: '1950' } : {});
          }
          case 7: {
            const edge = pick(graph.parents.values().toArray());
            return edge
              ? { type: Op.ParentRemove, memberId: edge.childId, otherMemberId: edge.parentId, version: edge.version }
              : person(`${tag}-${index}`);
          }
          case 8: {
            const current = mains(graph, a);
            return {
              type: Op.MainParentsSet,
              memberId: a,
              expectedParentIds: current,
              parentIds: [b],
              keepReplaced: next() > 0.5,
            };
          }
          case 10:
          case 11: {
            return { type: Op.PhotoLink, memberId: a, version: version(a) };
          }
          case 12: {
            return { type: Op.PhotoUnlink, memberId: a, version: version(a) };
          }
          case 13: {
            return { type: Op.PersonUpdate, memberId: a, version: version(a), notes: tag, died: '1980' };
          }
          case 9: {
            return { type: Op.OpeningSet, memberId: next() > 0.3 ? a : undefined };
          }
          default: {
            return { type: Op.PlaceholderTake, memberId: a, otherMemberId: b };
          }
        }
      });
    };

    /** Takes away people without parents until none is left; a loop is what never goes. Independent of the rule itself. */
    const isAcyclic = (graph: FamilyGraph, follow: (edge: FamilyParentEdge) => boolean) => {
      let edges = graph.parents.values().filter(follow).toArray();
      for (;;) {
        const children = new Set(edges.map((edge) => edge.childId));
        const left = edges.filter((edge) => children.has(edge.parentId));
        if (left.length === edges.length) {
          return edges.length === 0;
        }
        edges = left;
      }
    };

    const plain = (graph: FamilyGraph) => ({
      members: graph.members
        .values()
        .map(({ version: _, ...row }) => row)
        .toArray()
        .toSorted((a, b) => a.id.localeCompare(b.id)),
      partnerships: graph.partnerships
        .values()
        .map(({ version: _, ...row }) => row)
        .toArray()
        .toSorted((a, b) => a.id.localeCompare(b.id)),
      parents: [...graph.parents]
        .map(([key, { version: _, ...row }]) => ({ key, ...row }))
        .toSorted((a, b) => a.key.localeCompare(b.key)),
      opening: graph.openingMemberId,
      photos: Object.fromEntries(graph.photos),
      portraits: Object.fromEntries([...graph.portraits].map(([id, { checksum }]) => [id, checksum])),
    });

    /** A batch with photo links behind its operations, and now and then a portrait set or removed with it. */
    const applyRandom = (graph: FamilyGraph, operations: FamilyOperationDto[], next: () => number, tag: string) => {
      const after = cloneFamilyGraph(graph);
      const photos = new Map(
        operations.map((operation, index): [number, FamilyPhotoLink] => [
          index,
          { identityId: `identity-${tag}-${index}`, linkedById: 'actor', viaSpace: false, spaceId: null },
        ]),
      );
      for (const [index, operation] of operations.entries()) {
        if (operation.type === Op.PersonAdd && next() > 0.5) {
          photos.delete(index);
        }
      }
      applyFamilyOperations(after, operations, context({ photos }));
      const ids = after.members.keys().toArray();
      const id = ids[Math.floor(next() * ids.length)];
      if (id !== undefined && next() > 0.6) {
        if (after.portraits.has(id)) {
          after.portraits.delete(id);
        } else {
          after.portraits.set(id, { checksum: `portrait-${tag}`, contentType: 'image/jpeg', data: Buffer.from(tag) });
          settlePlaceholder(after, id);
        }
      }
      assertFamilyRules(after);
      return after;
    };

    it('restores any batch exactly, and no accepted batch breaks a rule', () => {
      let accepted = 0;
      let withPhotos = 0;
      let withPortraits = 0;
      for (let seed = 1; seed <= 400; seed++) {
        const next = random(seed);
        let graph = family();
        for (let step = 1; step <= 8; step++) {
          const operations = randomBatch(graph, next, `s${step}`);
          let after: FamilyGraph;
          try {
            after = applyRandom(graph, operations, next, `s${step}`);
          } catch (error) {
            expect(error instanceof FamilyRuleError || error instanceof FamilyConflictError, `seed ${seed}`).toBe(true);
            continue;
          }
          accepted++;
          const diff = diffFamilyGraph(graph, after);
          const inverse = inverseOf(diff);
          const touched = touchedRows(diff, step);
          withPhotos += diff.photos.size > 0 ? 1 : 0;
          withPortraits += diff.portraits.size > 0 ? 1 : 0;
          // As the write does: the row of a person whose photo or portrait changed counts as changed too.
          for (const id of [...diff.members.keys(), ...diff.photos.keys(), ...diff.portraits.keys()]) {
            const row = after.members.get(id);
            if (row) {
              row.version = step;
            }
          }
          for (const id of diff.partnerships.keys()) {
            const row = after.partnerships.get(id);
            if (row) {
              row.version = step;
            }
          }
          for (const key of diff.parents.keys()) {
            const row = after.parents.get(key);
            if (row) {
              row.version = step;
            }
          }
          assertUntouched(after, touched);
          const back = cloneFamilyGraph(after);
          const keptPortraits = new Map(
            [...diff.portraits]
              .filter(([, change]) => change.before)
              .map(([id, change]): [string, FamilyPortrait] => [id, change.before!]),
          );
          restoreFamilyGraph(back, JSON.parse(JSON.stringify(inverse)), previousPhotos(diff), keptPortraits);
          assertFamilyRules(back);
          expect(plain(back), `seed ${seed} step ${step}`).toEqual(plain(graph));

          // independent check: no main or blood loop, never three main parents
          for (const id of after.members.keys()) {
            expect(mains(after, id).length).toBeLessThanOrEqual(2);
          }
          expect(
            isAcyclic(after, (edge) => edge.isMain),
            `seed ${seed} step ${step}`,
          ).toBe(true);
          const blood = new Set<unknown>([null, FamilyParentKind.Birth, FamilyParentKind.Adoptive]);
          expect(
            isAcyclic(after, (edge) => blood.has(edge.kind)),
            `seed ${seed} step ${step}`,
          ).toBe(true);
          // and nothing points at somebody who is not in the tree
          const ends = [
            ...after.parents.values().flatMap((edge) => [edge.childId, edge.parentId]),
            ...after.partnerships.values().flatMap((edge) => [edge.memberAId, edge.memberBId]),
            ...after.photos.keys(),
            ...after.portraits.keys(),
          ];
          expect(ends.filter((id) => !after.members.has(id))).toEqual([]);
          graph = after;
        }
      }
      expect(accepted).toBeGreaterThan(500);
      expect(withPhotos).toBeGreaterThan(100);
      expect(withPortraits).toBeGreaterThan(100);
    });

    it('refuses a person who is not in the tree, wherever an operation names one', () => {
      const graph = family();
      const elsewhere = 'member-of-another-tree';
      const version = 0;
      const operations: FamilyOperationDto[] = [
        { type: Op.PersonUpdate, memberId: elsewhere, version, name: 'x' },
        { type: Op.PersonRemove, memberId: elsewhere, version },
        { type: Op.PlaceholderTake, memberId: 'theo', otherMemberId: elsewhere },
        { type: Op.PlaceholderTake, memberId: elsewhere, otherMemberId: 'theo' },
        couple('new', 'theo', elsewhere),
        couple('new', elsewhere, 'theo'),
        parent('theo', elsewhere),
        parent(elsewhere, 'theo'),
        { type: Op.MainParentsSet, memberId: 'theo', expectedParentIds: [], parentIds: [elsewhere] },
        { type: Op.OpeningSet, memberId: elsewhere },
        { type: Op.PhotoLink, memberId: elsewhere, version },
        { type: Op.PhotoUnlink, memberId: elsewhere, version },
      ];
      for (const operation of operations) {
        expect(() => apply(graph, [operation]), JSON.stringify(operation)).toThrow();
      }
    });

    it('is refused when a touched row changed, or somebody built on an added person', () => {
      const graph = family();
      const after = apply(graph, [person('new')]);
      const diff = diffFamilyGraph(graph, after);
      after.members.get('new')!.version = 5;
      expect(() => assertUntouched(after, touchedRows(diff, 4))).toThrow('Something changed since');
      expect(() => assertUntouched(after, touchedRows(diff, 5))).not.toThrow();

      const built = apply(after, [person('kid'), parent('kid', 'new')]);
      expect(() => restoreFamilyGraph(built, inverseOf(diff), new Map(), new Map())).toThrow('Something changed since');
    });
  });
});
