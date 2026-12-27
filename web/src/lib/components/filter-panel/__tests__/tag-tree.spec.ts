import type { TagOption } from '../filter-panel';
import { buildTagTree, hasLevels, pathsAbove, tagLevelName, tagParentPath, visibleTagRows } from '../tag-tree';

// Every level is listed, as the server lists them since #891, sorted by path.
const deep: TagOption[] = [
  { id: 'food', name: 'Food' },
  { id: 'travel', name: 'Travel' },
  { id: 'europe', name: 'Travel/Europe' },
  { id: 'greece', name: 'Travel/Europe/Greece' },
  { id: 'italy', name: 'Travel/Europe/Italy' },
];

describe('tag paths', () => {
  it('splits a path into its own level and the levels above', () => {
    expect(tagLevelName('Travel/Europe/Greece')).toBe('Greece');
    expect(tagParentPath('Travel/Europe/Greece')).toBe('Travel/Europe');
    expect(tagLevelName('Food')).toBe('Food');
    expect(tagParentPath('Food')).toBe('');
  });
});

describe('buildTagTree', () => {
  it('nests each tag under the level above it and names it by its own level', () => {
    const roots = buildTagTree(deep);

    expect(roots.map(({ name }) => name)).toEqual(['Food', 'Travel']);
    const [europe] = roots[1].children;
    expect(europe).toMatchObject({ name: 'Europe', path: 'Travel/Europe', depth: 1, ids: ['europe'] });
    expect(europe.children.map(({ name, depth }) => [name, depth])).toEqual([
      ['Greece', 2],
      ['Italy', 2],
    ]);
  });

  it('counts every tag below a level', () => {
    const roots = buildTagTree(deep);

    expect(roots[0].inside).toBe(0);
    expect(roots[1].inside).toBe(3);
    const [europe] = roots[1].children;
    expect(europe.inside).toBe(2);
  });

  it('hangs a tag under the nearest listed level, showing the rest of its path', () => {
    const roots = buildTagTree([
      { id: 'travel', name: 'Travel' },
      { id: 'oia', name: 'Travel/Europe/Greece/Oia' },
    ]);

    expect(roots).toHaveLength(1);
    const [oia] = roots[0].children;
    expect(oia).toMatchObject({ name: 'Europe/Greece/Oia', depth: 1 });
  });

  it('keeps a list that names no levels flat, with full paths, as before #891', () => {
    const roots = buildTagTree([
      { id: 'rome', name: 'Events/2024/Rome' },
      { id: 'oslo', name: 'Events/2025/Oslo' },
    ]);

    expect(hasLevels(roots)).toBe(false);
    expect(roots.map(({ name }) => name)).toEqual(['Events/2024/Rome', 'Events/2025/Oslo']);
  });

  it('keeps one row per tag when two users’ tags share a path', () => {
    const roots = buildTagTree([
      { id: 'mine', name: 'Travel' },
      { id: 'theirs', name: 'Travel' },
      { id: 'brooklyn', name: 'Travel/Brooklyn' },
    ]);

    expect(roots).toHaveLength(1);
    expect(roots[0].ids).toEqual(['mine', 'theirs']);
    expect(visibleTagRows(roots, () => false).map(({ id, first }) => [id, first])).toEqual([
      ['mine', true],
      ['theirs', false],
    ]);
  });
});

describe('visibleTagRows', () => {
  it('shows only the top levels while every branch is closed', () => {
    expect(visibleTagRows(buildTagTree(deep), () => false).map(({ id }) => id)).toEqual(['food', 'travel']);
  });

  it('shows an open branch depth first, in path order', () => {
    const rows = visibleTagRows(buildTagTree(deep), () => true);

    expect(rows.map(({ id }) => id)).toEqual(['food', 'travel', 'europe', 'greece', 'italy']);
  });

  it('shows nothing below a closed level, whatever is open under it', () => {
    const rows = visibleTagRows(buildTagTree(deep), ({ path }) => path !== 'Travel');

    expect(rows.map(({ id }) => id)).toEqual(['food', 'travel']);
  });
});

describe('pathsAbove', () => {
  it('names every level above the given tags', () => {
    expect([...pathsAbove(deep, ['greece'])].toSorted()).toEqual(['Travel', 'Travel/Europe']);
    expect(pathsAbove(deep, ['food']).size).toBe(0);
  });
});
