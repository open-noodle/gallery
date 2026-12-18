import { ScopedPersonProfileType } from '@immich/sdk';
import { describe, expect, it, vi } from 'vitest';
import { familyGraph, marais, member } from './family.test-helpers.ts';
import {
  addPersonOperation,
  isBlocked,
  newId,
  planRelations,
  relationAt,
  splitsTree,
  type Placing,
  type RelationKind,
} from './plan.ts';

const existing = (id: string): Placing => ({ memberId: id, name: id, isNew: false });
const added: Placing = { memberId: 'new', name: 'Clara Wynn', isNew: true };
const plan = (build: Parameters<typeof familyGraph>[0], placing: Placing, target: string, kind: RelationKind) =>
  planRelations(familyGraph(build), placing, target)[kind];
const blocked = (result: ReturnType<typeof plan>) => (isBlocked(result) ? result.blocked.key : undefined);
const allowed = (result: ReturnType<typeof plan>) => {
  if (isBlocked(result)) {
    throw new Error(result.blocked.key);
  }
  return result;
};

describe('a new person', () => {
  it('becomes a partner with a partnership only, and asks about children with one parent', () => {
    const build = { people: ['theo', 'alex', 'juno'], parents: { alex: ['theo'], juno: ['theo'] } };
    const result = allowed(plan(build, added, 'theo', 'partner'));
    expect(result.operations).toEqual([
      { type: 'partnership-add', partnershipId: expect.any(String), memberId: 'theo', otherMemberId: 'new' },
    ]);
    expect(result.followUp).toEqual({ type: 'second-parent', memberId: 'new', childIds: ['alex', 'juno'] });
    expect(result.say).toEqual({ key: 'family_drop_partner', values: { person: 'Clara', target: 'Theo' } });
  });

  it('asks nothing when there are no such children', () => {
    expect(allowed(plan(marais(), added, 'juno', 'partner')).followUp).toBeUndefined();
  });

  it('becomes a parent, main while there is room', () => {
    const one = allowed(plan({ people: ['a', 'p'], parents: { a: ['p'] } }, added, 'a', 'parent'));
    expect(one.operations).toEqual([{ type: 'parent-add', memberId: 'a', otherMemberId: 'new' }]);
    expect(one.say.key).toBe('family_drop_parent');
    expect(one.followUp).toBeUndefined();

    const third = allowed(plan(marais(), added, 'alex', 'parent'));
    expect(third.say.key).toBe('family_drop_another_parent');
    expect(third.followUp).toEqual({ type: 'kind', childId: 'alex', parentId: 'new' });
  });

  it('becomes a child of both, when there is one partner', () => {
    const result = allowed(plan(marais(), added, 'johan', 'child'));
    expect(result.operations.map((operation) => operation.otherMemberId)).toEqual(['johan', 'ruth']);
    expect(result.say).toMatchObject({ key: 'family_drop_child_of_two', values: { target: 'Johan', second: 'Ruth' } });
    expect(result.followUp).toBeUndefined();
  });

  it('with several partners, starts with the current one and asks', () => {
    const result = allowed(plan(marais(), added, 'theo', 'child'));
    expect(result.operations.map((operation) => operation.otherMemberId)).toEqual(['theo', 'lena']);
    expect(result.followUp).toEqual({
      type: 'other-parent',
      childId: 'new',
      memberId: 'theo',
      options: ['vera', 'lena'],
    });
  });

  it('with one partner and children without a second parent, asks too', () => {
    const build = { people: ['a', 'b', 'kid'], parents: { kid: ['a'] }, couples: [['a', 'b'] as [string, string]] };
    expect(allowed(plan(build, added, 'a', 'child')).followUp).toMatchObject({ type: 'other-parent', options: ['b'] });
  });

  it('becomes a sibling by sharing parents', () => {
    const result = allowed(plan(marais(), added, 'alex', 'sibling'));
    expect(result.operations).toEqual([
      { type: 'parent-add', memberId: 'new', otherMemberId: 'theo' },
      { type: 'parent-add', memberId: 'new', otherMemberId: 'vera' },
    ]);
  });

  it('becomes a sibling through an unknown parent when there is none', () => {
    const result = allowed(plan({ people: ['a'] }, added, 'a', 'sibling'));
    const placeholderId = result.operations[0].memberId;
    expect(result.operations).toEqual([
      { type: 'person-add', memberId: placeholderId, isPlaceholder: true },
      { type: 'parent-add', memberId: 'a', otherMemberId: placeholderId },
      { type: 'parent-add', memberId: 'new', otherMemberId: placeholderId },
    ]);
  });

  it('takes an unknown place', () => {
    const build = {
      people: ['a', 'b', ['unknown', member('unknown', { name: '', isPlaceholder: true })] as [string, object]],
      parents: { a: ['unknown'], b: ['unknown'] },
    };
    const result = allowed(plan(build as never, added, 'unknown', 'partner'));
    expect(result.take).toBe(true);
    expect(result.operations).toEqual([{ type: 'placeholder-take', memberId: 'new', otherMemberId: 'unknown' }]);
    expect(blocked(plan(build as never, existing('a'), 'unknown', 'partner'))).toBe('family_drop_related_already');
  });
});

describe('someone already in the tree', () => {
  it('moves to other parents, saying what it replaces', () => {
    const result = allowed(plan(marais(), existing('nico'), 'johan', 'child'));
    expect(result.operations).toEqual([
      {
        type: 'main-parents-set',
        memberId: 'nico',
        parentIds: ['johan', 'ruth'],
        expectedParentIds: ['theo', 'lena'],
      },
    ]);
    expect(result.say.key).toBe('family_drop_move_child_of_two');
  });

  it('moves to become a sibling, or brings their parents along', () => {
    const move = allowed(plan(marais(), existing('nico'), 'alex', 'sibling'));
    expect(move.say.key).toBe('family_drop_move_sibling');
    const bring = allowed(plan(marais(), existing('alex'), 'lena', 'sibling'));
    expect(bring.operations).toEqual([
      { type: 'parent-add', memberId: 'lena', otherMemberId: 'theo' },
      { type: 'parent-add', memberId: 'lena', otherMemberId: 'vera' },
    ]);
  });

  it.each([
    ['theo', 'alex', 'child', 'family_drop_target_descends'],
    ['alex', 'theo', 'parent', 'family_drop_person_descends'],
    ['alex', 'theo', 'child', 'family_drop_already_child'],
    ['theo', 'alex', 'parent', 'family_drop_already_parent'],
    ['theo', 'lena', 'child', 'family_drop_are_partners'],
    ['theo', 'alex', 'partner', 'family_drop_in_line'],
    ['alex', 'johan', 'partner', 'family_drop_in_line'],
    ['alex', 'johan', 'sibling', 'family_drop_in_line'],
    ['alex', 'juno', 'sibling', 'family_drop_already_siblings'],
  ] as [string, string, RelationKind, string][])('%s on %s as %s: %s', (from, to, kind, key) => {
    expect(blocked(plan(marais(), existing(from), to, kind))).toBe(key);
  });

  it('refuses a second undated partnership, but not a dated one', () => {
    const build = (startDate: string | null) => ({
      people: ['a', 'b'],
      couples: [['a', 'b', { startDate }] as [string, string, object]],
    });
    expect(blocked(plan(build(null) as never, existing('b'), 'a', 'partner'))).toBe('family_drop_already_partners');
    expect(blocked(plan(build('1990') as never, existing('b'), 'a', 'partner'))).toBeUndefined();
  });

  it('lets a former step-child and step-parent be partners', () => {
    const build = marais();
    build.parents!.alex = ['theo', 'vera'];
    expect(blocked(plan(build, existing('alex'), 'lena', 'partner'))).toBeUndefined();
  });
});

describe('relationAt', () => {
  it.each([
    [0, 0, 'partner'],
    [20, 20, 'partner'],
    [0, -60, 'parent'],
    [0, 60, 'child'],
    [60, 0, 'sibling'],
    [-60, 0, 'sibling'],
    [50, -49, 'sibling'],
    [49, -50, 'parent'],
  ] as const)('%d,%d is %s', (dx, dy, kind) => expect(relationAt(dx, dy, 40)).toBe(kind));
});

describe('splitsTree', () => {
  it.each([
    ['theo', true],
    ['johan', false],
    ['nico', false],
    ['vera', false],
  ] as const)('removing %s: %s', (id, splits) => expect(splitsTree(familyGraph(marais()), id)).toBe(splits));
});

describe('addPersonOperation', () => {
  it('adds by name, from photos, and by copy or link', () => {
    expect(addPersonOperation('n', { type: 'name', name: 'Pieter' })).toEqual({
      type: 'person-add',
      memberId: 'n',
      name: 'Pieter',
    });
    const profile = { type: ScopedPersonProfileType.Person, id: 'p' };
    expect(addPersonOperation('n', { type: 'profile', name: 'A', profile, birthDate: '1980-01-02' })).toEqual({
      type: 'person-add',
      memberId: 'n',
      name: 'A',
      profile,
      born: '1980-01-02',
    });
    expect(addPersonOperation('n', { type: 'copy', name: 'A', treeId: 't', memberId: 'm', link: true })).toEqual({
      type: 'copy',
      memberId: 'n',
      sourceTreeId: 't',
      sourceMemberId: 'm',
      link: true,
    });
  });
});

describe('newId', () => {
  it('makes a version 4 UUID where randomUUID does not exist, as on plain http', () => {
    const randomUUID = vi.spyOn(crypto, 'randomUUID').mockImplementation(() => {
      throw new TypeError('crypto.randomUUID is not a function');
    });
    const ids = Array.from({ length: 50 }, () => newId());
    randomUUID.mockRestore();
    expect(new Set(ids).size).toBe(50);
    for (const id of ids) {
      expect(id).toMatch(/^[\da-f]{8}-[\da-f]{4}-4[\da-f]{3}-[89ab][\da-f]{3}-[\da-f]{12}$/);
    }
  });
});
