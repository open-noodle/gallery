import {
  Finding,
  PlanNode,
  causesOf,
  costOf,
  explain,
  isGrowing,
  judge,
  statementOf,
} from 'test/medium/specs/gallery/read-cost.measure.js';

// The rules of the read cost gate, and what it says when one is broken. Needs no database.

const node = (type: string, pages: number, rows: number, rest: Partial<PlanNode> = {}): PlanNode => ({
  'Node Type': type,
  'Actual Rows': rows,
  'Actual Loops': 1,
  'Shared Hit Blocks': pages,
  'Shared Read Blocks': 0,
  ...rest,
});
const cost = (pages: number, rows = 0) => costOf([statementOf('SELECT 1', node('Result', pages, rows))]);

describe('read cost rules', () => {
  it.each([
    { title: 'the same work', before: cost(500), after: cost(500), verdict: 'ok', listed: false },
    // A table scan of a small server, and the index lookups that replace it.
    { title: 'a cheaper plan', before: cost(440, 24_000), after: cost(2900, 4600), verdict: 'ok', listed: false },
    {
      title: 'a little growth of a large read',
      before: cost(90_000),
      after: cost(99_000),
      verdict: 'ok',
      listed: false,
    },
    { title: 'growth between the two limits', before: cost(5000), after: cost(9000), verdict: 'ok', listed: true },
    { title: 'five times the pages', before: cost(2000), after: cost(10_000), verdict: 'grows', listed: true },
    { title: 'five times the rows', before: cost(9, 20_000), after: cost(9, 100_000), verdict: 'grows', listed: true },
  ])('answers $verdict for $title', ({ before, after, verdict, listed }) => {
    expect(judge(before, after)).toBe(verdict);
    expect(isGrowing(before, after)).toBe(listed);
  });

  it('lets a read on the list grow, until it costs far more than was accepted', () => {
    expect(judge(cost(1000), cost(50_000), [50_000, 0])).toBe('ok');
    expect(judge(cost(1000), cost(150_000), [50_000, 0])).toBe('ok');
    expect(judge(cost(1000), cost(250_000), [50_000, 0])).toBe('worse');
    expect(judge(cost(0, 1000), cost(0, 500_000), [0, 50_000])).toBe('worse');
    // Below the size that matters, whatever the factor.
    expect(judge(cost(10), cost(20_000), [1000, 0])).toBe('ok');
  });

  it('never accepts a read that throws', () => {
    expect(judge(cost(1), costOf([], 'canceling statement due to statement timeout'), [50_000, 0])).toBe('error');
  });
});

const origin = {
  name: 'Error',
  message: 'origin',
  stack: [
    'Error: origin',
    '    at OriginRecorder.transformQuery (/work/server/test/medium/specs/gallery/read-cost.measure.ts:1:1)',
    '    at MapRepository.getMapMarkers (/work/server/src/repositories/map.repository.ts:42:7)',
    '    at MapService.getMapMarkers (/work/server/src/services/map.service.ts:7:7)',
  ].join('\n'),
};
const plan = (pages: number) =>
  node('Aggregate', pages, 1, {
    Plans: [node('Seq Scan', pages, 100, { 'Relation Name': 'asset', 'Rows Removed by Filter': pages * 10 })],
  });

const read = (pages: number) =>
  costOf([statementOf('SELECT cheap', node('Result', 1, 1)), statementOf('SELECT dear', plan(pages), origin)]);

const scan = (rows: number) =>
  costOf([
    statementOf('SELECT pages', node('Index Scan', 4000, 1, { 'Relation Name': 'album' })),
    statementOf('SELECT rows', node('Seq Scan', 20, rows, { 'Relation Name': 'tag_asset' })),
  ]);

describe('read cost explanation', () => {
  const finding: Finding = {
    viewer: 'personal',
    read: 'own: map',
    plan: 'fresh',
    verdict: 'grows',
    before: read(2000),
    after: read(10_000),
    otherPlan: 'grows',
  };
  const server = { assets: 20_000, unrelated: 80_000 };

  it('names the read, the repository method and the step to look at', () => {
    const { title, lines, source, detail } = explain(finding, server);

    expect(title).toContain('own: map');
    expect(source).toMatchObject({ file: 'src/repositories/map.repository.ts', line: 42 });
    expect(source?.name).toBe('MapRepository.getMapMarkers');
    expect(lines.join('\n')).toMatch(/Costliest step: .*"asset"/);
    expect(lines.join('\n')).toContain('Try: ');
    expect(detail).toContain('SELECT dear');
    expect(detail).not.toContain('SELECT cheap');
  });

  it('looks at rows when the pages did not grow', () => {
    const { lines, detail } = explain({ ...finding, before: scan(20_000), after: scan(100_000) }, server);
    expect(lines.join('\n')).toMatch(/Costliest step: Seq Scan on "tag_asset"/);
    expect(detail).toContain('SELECT rows');
  });

  it('puts reads of the same query together', () => {
    const map = explain(finding, server);
    const other = explain({ ...finding, viewer: 'album' }, server);
    expect(causesOf([map, other])).toEqual([
      {
        title: 'MapRepository.getMapMarkers, server/src/repositories/map.repository.ts:42',
        worst: map,
        others: [other.title],
      },
    ]);
  });

  it('gives the error of a read that throws', () => {
    const { lines } = explain({ ...finding, verdict: 'error', after: costOf([], 'column does not exist') }, server);
    expect(lines).toEqual(['The read failed: column does not exist']);
  });
});
