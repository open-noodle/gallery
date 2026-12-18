import { describe, expect, it } from 'vitest';
import { familyGraph, marais } from './family.test-helpers.ts';
import { componentsOf, openingRoot } from './graph.ts';
import { COLUMN, ROW, layoutFamily } from './layout.ts';

const rowOf = (layout: ReturnType<typeof layoutFamily>, id: string) => (layout.positions.get(id)!.y - 100) / ROW;
const yOf = (layout: ReturnType<typeof layoutFamily>, id: string) => layout.positions.get(id)!.y;
const xOf = (layout: ReturnType<typeof layoutFamily>, id: string) => layout.positions.get(id)!.x;

const expectNoOverlap = (layout: ReturnType<typeof layoutFamily>) => {
  const points = [...layout.positions];
  for (const [index, [id, a]] of points.entries()) {
    for (const [other, b] of points.slice(index + 1)) {
      if (a.y === b.y) {
        expect(Math.abs(a.x - b.x), `${id} and ${other}`).toBeGreaterThanOrEqual(COLUMN - 0.001);
      }
    }
  }
};

describe('layoutFamily', () => {
  it('puts generations in rows, oldest at the top', () => {
    const layout = layoutFamily(familyGraph(marais()), { follow: ['johan'] });
    // Ruth's parents, drawn beside Johan's line, are the oldest.
    expect(rowOf(layout, 'abe')).toBe(0);
    expect(rowOf(layout, 'johan')).toBe(1);
    expect(rowOf(layout, 'ruth')).toBe(1);
    expect(rowOf(layout, 'theo')).toBe(2);
    expect(rowOf(layout, 'alex')).toBe(3);
    expectNoOverlap(layout);
  });

  it('opens on the line that draws the most people, and draws the line that married in beside it', () => {
    const graph = familyGraph(marais());
    // Johan's line draws Johan, Ruth, Theo, Vera, Lena and three children; Abe's draws two more and everyone.
    expect(openingRoot(graph, componentsOf(graph)[0])).toBe('abe');
    const layout = layoutFamily(graph, { follow: ['johan'] });
    expect(layout.roots[0]).toBe('johan');
    expect(layout.positions.size).toBe(graph.members.size);
    expect(layout.sides).toEqual([]);
    expect(yOf(layout, 'abe')).toBe(yOf(layout, 'johan') - ROW);
    expect(yOf(layout, 'ruth')).toBe(yOf(layout, 'johan'));
    expectNoOverlap(layout);
  });

  it('draws the families of both partners', () => {
    const graph = familyGraph({
      people: [
        'granpa',
        'granma',
        'uncle',
        'ivan',
        'hanlie',
        'mother',
        'aunt',
        'pierre',
        'gudrin',
        'stanley',
        'claire',
      ],
      couples: [
        ['ivan', 'hanlie'],
        ['gudrin', 'stanley'],
      ],
      parents: {
        ivan: ['granpa', 'granma'],
        uncle: ['granpa', 'granma'],
        hanlie: ['mother'],
        aunt: ['mother'],
        pierre: ['hanlie', 'ivan'],
        gudrin: ['hanlie', 'ivan'],
        claire: ['gudrin', 'stanley'],
      },
    });
    for (const follow of [[], ['ivan'], ['hanlie']]) {
      const layout = layoutFamily(graph, { follow });
      expect(layout.positions.size).toBe(graph.members.size);
      expect(layout.sides).toEqual([]);
      expect(yOf(layout, 'mother')).toBe(yOf(layout, 'granpa'));
      // Nobody stands between the partners.
      const [left, right] = [xOf(layout, 'ivan'), xOf(layout, 'hanlie')].toSorted((a, b) => a - b);
      const between = [...layout.positions].filter(
        ([, point]) => point.y === yOf(layout, 'ivan') && point.x > left && point.x < right,
      );
      expect(between).toEqual([]);
      expectNoOverlap(layout);
    }
  });

  it('hides nobody, even the family of the partner of a middle sibling', () => {
    const layout = layoutFamily(
      familyGraph({
        people: ['top', 'a', 'b', 'c', 'pa', 'pb', 'pc', 'ga', 'gb', 'gc'],
        couples: [
          ['a', 'pa'],
          ['b', 'pb'],
          ['c', 'pc'],
        ],
        parents: { a: ['top'], b: ['top'], c: ['top'], pa: ['ga'], pb: ['gb'], pc: ['gc'] },
      }),
      { follow: ['top'] },
    );
    expect(layout.sides).toEqual([]);
    expect(layout.positions.size).toBe(10);
    expect(layout.lines.some((line) => line.childId === 'pb')).toBe(true);
    expectNoOverlap(layout);
  });

  it('hides a family only when the viewer asks, and says whose can be hidden', () => {
    const graph = familyGraph({
      people: ['gran', 'ivan', 'hanlie', 'mother', 'aunt', 'kid'],
      couples: [['ivan', 'hanlie']],
      parents: { ivan: ['gran'], hanlie: ['mother'], aunt: ['mother'], kid: ['ivan', 'hanlie'] },
    });
    const shown = layoutFamily(graph, { follow: ['ivan'] });
    expect(shown.joined).toEqual(['hanlie']);
    expect(shown.sides).toEqual([]);

    const hidden = layoutFamily(graph, { follow: ['ivan'], hidden: ['hanlie'] });
    expect(hidden.sides).toEqual(['hanlie']);
    expect(hidden.joined).toEqual([]);
    expect([...hidden.positions.keys()].toSorted()).toEqual(['gran', 'hanlie', 'ivan', 'kid']);
  });

  it('opens where an editor chose, for everyone', () => {
    const graph = familyGraph({ ...marais(), opening: 'johan' });
    expect(layoutFamily(graph).roots[0]).toBe('johan');
  });

  it('breaks ties by earliest birth, then id', () => {
    const tie = familyGraph({
      people: [['b', { born: '1900' }], ['a', { born: '1899' }], 'kid'],
      parents: { kid: ['b', 'a'] },
    });
    expect(openingRoot(tie, componentsOf(tie)[0])).toBe('a');
    const plain = familyGraph({ people: ['b', 'a', 'kid'], parents: { kid: ['b', 'a'] } });
    expect(openingRoot(plain, componentsOf(plain)[0])).toBe('a');
  });

  it('stands someone with two marriages between their partners, each with their own children', () => {
    const layout = layoutFamily(familyGraph(marais()));
    expect(xOf(layout, 'vera')).toBeLessThan(xOf(layout, 'theo'));
    expect(xOf(layout, 'theo')).toBeLessThan(xOf(layout, 'lena'));
    expect(xOf(layout, 'alex')).toBeLessThan(xOf(layout, 'juno'));
    expect(xOf(layout, 'juno')).toBeLessThan(xOf(layout, 'nico'));
    const lines = Object.fromEntries(layout.lines.map((line) => [line.key, line]));
    expect(lines['couple:theo:vera'].ended).toBe(true);
    expect(lines['couple:lena:theo'].ended).toBe(false);
    expect(layout.labels.map((item) => item.text)).toEqual(expect.arrayContaining(['1977–85', '1988', '1949']));
  });

  it('draws a pair once however often they married', () => {
    const layout = layoutFamily(
      familyGraph({
        people: ['a', 'b'],
        couples: [
          ['a', 'b', { id: 'one', startDate: '1990', endDate: '1995' }],
          ['a', 'b', { id: 'two', startDate: '2001' }],
        ],
      }),
    );
    expect(layout.lines.filter((line) => line.coupleKey)).toHaveLength(1);
    expect(layout.lines[0].ended).toBe(false);
    expect(layout.hits[0].couple!.partnershipIds).toEqual(['one', 'two']);
    expect(layout.labels[0].text).toBe('2001');
  });

  it('draws parents who were never partners as a couple', () => {
    const layout = layoutFamily(familyGraph({ people: ['a', 'b', 'kid'], parents: { kid: ['a', 'b'] } }));
    expect(layout.positions.size).toBe(3);
    expect(layout.lines.map((line) => line.key).toSorted()).toEqual(['child:kid', 'couple:a:b']);
  });

  it('hangs children of one parent from that parent', () => {
    const layout = layoutFamily(familyGraph({ people: ['a', 'kid'], parents: { kid: ['a'] } }));
    expect(xOf(layout, 'a')).toBe(xOf(layout, 'kid'));
    expect(layout.lines).toHaveLength(1);
  });

  it('keeps the lines of someone with children alone and with a partner from crossing', () => {
    const layout = layoutFamily(
      familyGraph({
        people: ['theo', 'lena', 'alex', 'juno', 'nico'],
        couples: [['theo', 'lena']],
        parents: { alex: ['theo'], juno: ['theo'], nico: ['theo', 'lena'] },
      }),
    );
    expect(xOf(layout, 'theo')).toBeLessThan(xOf(layout, 'lena'));
    expect(xOf(layout, 'alex')).toBeLessThan(xOf(layout, 'juno'));
    expect(xOf(layout, 'juno')).toBeLessThan(xOf(layout, 'nico'));
    const turn = (id: string) => /V([\d.-]+) Q/.exec(layout.lines.find((line) => line.childId === id)!.d)?.[1];
    expect(turn('juno')).not.toBe(turn('nico'));
  });

  it('orders siblings by birth, estimated when unknown', () => {
    const layout = layoutFamily(
      familyGraph({
        people: [
          'a',
          ['late', { born: '1990' }],
          ['early', { born: '1980-02' }],
          'unknown',
          ['grandkid', { born: '2030' }],
        ],
        parents: { late: ['a'], early: ['a'], unknown: ['a'], grandkid: ['unknown'] },
      }),
    );
    expect(xOf(layout, 'early')).toBeLessThan(xOf(layout, 'late'));
    expect(xOf(layout, 'late')).toBeLessThan(xOf(layout, 'unknown'));
  });

  it('places unconnected groups beside the main one, on the side they were dropped', () => {
    const build = { people: ['a', 'kid', 'lone'], parents: { kid: ['a'] } };
    expect(xOf(layoutFamily(familyGraph(build)), 'lone')).toBeGreaterThan(xOf(layoutFamily(familyGraph(build)), 'a'));
    const left = layoutFamily(familyGraph(build), { sides: new Map([['lone', -1]]) });
    expect(xOf(left, 'lone')).toBeLessThan(xOf(left, 'a'));
    expectNoOverlap(left);
  });

  it('draws an extra parent dashed when near, and as a badge when far or not drawn', () => {
    const near = layoutFamily(
      familyGraph({ ...marais(), parents: { ...marais().parents, alex: ['theo', 'vera', '+lena'] } }),
    );
    expect(near.extras.map(({ childId, parentId }) => [childId, parentId])).toEqual([['alex', 'lena']]);
    expect(near.badges).toEqual([]);

    const far = layoutFamily(
      familyGraph({ ...marais(), parents: { ...marais().parents, nico: ['theo', 'lena', '+johan'] } }),
    );
    expect(far.badges).toEqual([{ childId: 'nico', parentIds: ['johan'] }]);

    const undrawn = layoutFamily(
      familyGraph({ ...marais(), parents: { ...marais().parents, alex: ['theo', 'vera', '+hester'] } }),
      { follow: ['johan'] },
    );
    expect(undrawn.badges).toEqual([{ childId: 'alex', parentIds: ['hester'] }]);
  });

  it('survives loops through extra step parents and cousin marriages', () => {
    const loop = familyGraph({
      people: ['a', 'b'],
      parents: { b: ['a'], a: ['+b'] },
    });
    expect(layoutFamily(loop).positions.size).toBe(2);
    const cousins = familyGraph({
      people: ['gran', 'p', 'q', 'x', 'y', 'kid'],
      parents: { p: ['gran'], q: ['gran'], x: ['p'], y: ['q'], kid: ['x', 'y'] },
      couples: [['x', 'y']],
    });
    const layout = layoutFamily(cousins);
    expect(layout.positions.size).toBe(6);
    expectNoOverlap(layout);
  });

  it('lays out nothing for an empty tree', () => {
    expect(layoutFamily(familyGraph({ people: [] }))).toMatchObject({ roots: [], lines: [], sides: [] });
  });

  it('lays out a thousand people without overlap, quickly', () => {
    const people: string[] = ['p0'];
    const parents: Record<string, string[]> = {};
    for (let index = 1; index < 1000; index++) {
      people.push(`p${index}`);
      parents[`p${index}`] = [`p${Math.floor((index - 1) / 3)}`];
    }
    const start = performance.now();
    const layout = layoutFamily(familyGraph({ people, parents }));
    expect(performance.now() - start).toBeLessThan(1500);
    expect(layout.positions.size).toBe(1000);
    const rows = new Map<number, number[]>();
    for (const { x, y } of layout.positions.values()) {
      rows.set(y, [...(rows.get(y) ?? []), x]);
    }
    for (const xs of rows.values()) {
      const sorted = xs.toSorted((a, b) => a - b);
      for (let index = 1; index < sorted.length; index++) {
        expect(sorted[index] - sorted[index - 1]).toBeGreaterThanOrEqual(COLUMN - 0.001);
      }
    }
  });
});
