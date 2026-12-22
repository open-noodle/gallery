import {
  carriesAnyTag,
  explorerTagActions,
  orderForExplorer,
  ownTagIds,
  tagIdsOfValue,
} from '#lib/gallery/utils/tag-explorer.ts';
import { TreeNode } from '#lib/utils/tree-utils.ts';
import type { TagResponseDto } from '@immich/sdk';
import type { ActionItem } from '@immich/ui';

const { authManagerMock } = vi.hoisted(() => ({
  authManagerMock: { authenticated: true, user: { id: 'me' } },
}));

vi.mock('#lib/managers/auth-manager.svelte.js', () => ({ authManager: authManagerMock }));

const tag = (id: string, value: string, color?: string) => ({ id, value, color }) as TagResponseDto;
const ids = (tags: TagResponseDto[]) => tags.map(({ id }) => id);

describe('orderForExplorer', () => {
  it('puts the own tag last within its value and the others in reverse server order', () => {
    const tags = [tag('o1', 'Wedding'), tag('own', 'Wedding'), tag('o2', 'Wedding'), tag('h', 'Holiday')];

    expect(ids(orderForExplorer(tags, new Set(['own'])))).toEqual(['o2', 'o1', 'own', 'h']);
  });

  it("gives fromTags the own tag's id and colour for the value", () => {
    const tags = [tag('own', 'Wedding', '#own'), tag('other', 'Wedding', '#other')];
    const node = TreeNode.fromTags(orderForExplorer(tags, new Set(['own']))).traverse('Wedding');

    expect(node.id).toBe('own');
    expect(node.color).toBe('#own');
  });

  it("gives fromTags the first other tag's id and colour without an own tag", () => {
    const tags = [tag('first', 'Wedding', '#first'), tag('second', 'Wedding', '#second')];
    const node = TreeNode.fromTags(orderForExplorer(tags, new Set())).traverse('Wedding');

    expect(node.id).toBe('first');
    expect(node.color).toBe('#first');
  });

  it('keeps one node per value at every level of the hierarchy', () => {
    const tags = [tag('a1', 'A'), tag('a2', 'A'), tag('ab1', 'A/B'), tag('ab2', 'A/B')];
    const tree = TreeNode.fromTags(orderForExplorer(tags, new Set(['ab2'])));

    expect(tree.size).toBe(1);
    expect(tree.traverse('A').size).toBe(1);
    expect(tree.traverse('A/B').id).toBe('ab2');
  });
});

describe('tagIdsOfValue', () => {
  const tags = [tag('a1', 'A'), tag('ab1', 'A/B'), tag('a2', 'A'), tag('x', 'AB')];

  it('returns every id of exactly that value, in server order', () => {
    expect(tagIdsOfValue(tags, 'A')).toEqual(['a1', 'a2']);
  });

  it('returns no id of a parent, child or prefix value', () => {
    expect(tagIdsOfValue(tags, 'A/B')).toEqual(['ab1']);
    expect(tagIdsOfValue(tags, '')).toEqual([]);
    expect(tagIdsOfValue(tags, 'B')).toEqual([]);
  });
});

describe('explorerTagActions', () => {
  const actions = () => ({
    Create: { title: 'create', onAction: vi.fn() } as ActionItem,
    Update: { title: 'update', onAction: vi.fn(), $if: () => true } as ActionItem,
    Delete: { title: 'delete', onAction: vi.fn(), $if: () => true } as ActionItem,
  });
  const nodeWithId = (id: string | undefined) => {
    const node = TreeNode.fromTags(id ? [tag(id, 'Wedding')] : []).traverse('Wedding');
    return node;
  };

  it('offers edit and delete on the own tag of the value', () => {
    const { Update, Delete } = explorerTagActions(actions(), nodeWithId('own'), new Set(['own']));

    expect(Update.$if?.()).toBe(true);
    expect(Delete.$if?.()).toBe(true);
  });

  it("hides edit and delete on another user's tag", () => {
    const { Update, Delete } = explorerTagActions(actions(), nodeWithId('other'), new Set(['own']));

    expect(Update.$if?.()).toBe(false);
    expect(Delete.$if?.()).toBe(false);
  });

  it('keeps the original condition, such as the root having no edit', () => {
    const base = actions();
    base.Update.$if = () => false;

    expect(explorerTagActions(base, nodeWithId('own'), new Set(['own'])).Update.$if?.()).toBe(false);
  });

  it('leaves create unchanged', () => {
    const base = actions();

    expect(explorerTagActions(base, nodeWithId('other'), new Set()).Create).toBe(base.Create);
  });
});

describe('ownTagIds', () => {
  const owned = (id: string, value: string, ownerId?: string) => ({ id, value, ownerId }) as TagResponseDto;

  beforeEach(() => {
    authManagerMock.authenticated = true;
  });

  it("returns the ids whose ownerId is the caller's", () => {
    const tags = [owned('a', 'Wedding', 'me'), owned('b', 'Wedding', 'someone'), owned('c', 'Holiday', 'me')];

    expect(ownTagIds(tags)).toEqual(new Set(['a', 'c']));
  });

  it("treats a tag without ownerId as not the caller's, so edits stay hidden", () => {
    expect(ownTagIds([owned('a', 'Wedding')])).toEqual(new Set());
  });

  it('returns nothing when nobody is logged in', () => {
    authManagerMock.authenticated = false;

    expect(ownTagIds([owned('a', 'Wedding', 'me')])).toEqual(new Set());
  });
});

describe('carriesAnyTag', () => {
  it.each([
    { photo: ['other'], options: { tagId: 'own', tagIds: ['other', 'own'] }, expected: true },
    { photo: ['own'], options: { tagId: 'own', tagIds: ['other', 'own'] }, expected: true },
    { photo: ['own'], options: { tagId: 'own', tagIds: ['other'] }, expected: true },
    { photo: ['own'], options: { tagId: 'own', tagIds: [] }, expected: true },
    { photo: ['own'], options: { tagId: 'own' }, expected: true },
    { photo: ['other'], options: { tagId: 'own' }, expected: false },
    { photo: ['holiday'], options: { tagId: 'own', tagIds: ['other', 'own'] }, expected: false },
    { photo: [], options: { tagId: 'own', tagIds: ['other', 'own'] }, expected: false },
  ])('$photo for $options is $expected', ({ photo, options, expected }) => {
    expect(carriesAnyTag(photo, options)).toBe(expected);
  });
});
