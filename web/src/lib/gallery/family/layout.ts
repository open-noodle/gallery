import {
  componentsOf,
  estimateBirth,
  extraParentsOf,
  isEnded,
  mainChildrenOf,
  mainParentsOf,
  openingRoot,
  otherPartner,
  partnershipsOf,
  topOf,
  yearOf,
  type FamilyGraph,
} from './graph.ts';

// Where everybody goes on the board. Pure: no Svelte, no pixels of the viewport.

export const COLUMN = 150;
export const ROW = 226;
export const RADIUS = 40;
const SIBLING_GAP = 24;
const GROUP_GAP = 70;
const EXTRA_MAX_WIDTH = 620;

export type Point = { x: number; y: number };
/** Two people drawn together, or one parent of children with no second one. */
export type Couple = { key: string; a: string; b?: string; partnershipIds: string[]; ended: boolean; label: string };
export type FamilyLine = {
  key: string;
  d: string;
  childId?: string;
  coupleKey?: string;
  ended?: boolean;
  ids: string[];
};
export type FamilyLayout = {
  positions: Map<string, Point>;
  /** Whose line each group follows, the main group first. */
  roots: string[];
  lines: FamilyLine[];
  hits: { key: string; d: string; childId?: string; couple?: Couple }[];
  labels: { key: string; x: number; y: number; text: string }[];
  extras: { childId: string; parentId: string; d: string; x: number; y: number }[];
  /** Children with extra parents too far away to draw. */
  badges: { childId: string; parentIds: string[] }[];
  /** People who married in, whose own line is not drawn. */
  sides: string[];
};

type Block = {
  /** Whose block it is: the child its parents' line comes down to. */
  id: string;
  row: { id: string; x: number }[];
  children: { block: Block; offset: number }[];
  left: number[];
  right: number[];
};

const yearsText = (start: string | null, end: string | null) => {
  const from = yearOf(start);
  const to = yearOf(end);
  if (from !== undefined && to !== undefined) {
    const short = Math.floor(from / 100) === Math.floor(to / 100) ? String(to).slice(-2) : String(to);
    return `${from}–${short}`;
  }
  return from === undefined ? (to === undefined ? '' : `–${to}`) : String(from);
};

/** The couples a person is drawn with: partnerships, and second parents of their children. */
export const couplesOf = (graph: FamilyGraph, id: string): (Couple & { childIds: string[] })[] => {
  const couples = new Map<string, Couple & { childIds: string[] }>();
  const couple = (other: string | undefined) => {
    const key = [id, other ?? ''].toSorted().join(':');
    let found = couples.get(key);
    if (!found) {
      found = { key, a: id, b: other, partnershipIds: [], ended: false, label: '', childIds: [] };
      couples.set(key, found);
    }
    return found;
  };
  // Somebody's marriages in order, the same pair once.
  const partnerships = partnershipsOf(graph, id).toSorted(
    (m, n) => (yearOf(m.startDate) ?? 9999) - (yearOf(n.startDate) ?? 9999) || (m.id < n.id ? -1 : 1),
  );
  for (const edge of partnerships) {
    const found = couple(otherPartner(edge, id));
    found.partnershipIds.push(edge.id);
    found.ended = isEnded(edge);
    found.label = yearsText(edge.startDate, edge.endDate);
  }
  const births = new Map<string, number>();
  const children = mainChildrenOf(graph, id).map((edge) => edge.childId);
  for (const childId of children) {
    births.set(childId, estimateBirth(graph, childId));
  }
  for (const childId of children.toSorted((m, n) => births.get(m)! - births.get(n)! || (m < n ? -1 : 1))) {
    couple(mainParentsOf(graph, childId).find((parent) => parent !== id)).childIds.push(childId);
  }
  // In the order their children stand: with two or more partners the first is on the left, so is its line; children of
  // nobody else hang from the person in the middle.
  const paired = [...couples.values()].filter((item) => item.b !== undefined);
  const alone = [...couples.values()].filter((item) => item.b === undefined);
  return paired.length > 1 ? [paired[0], ...alone, ...paired.slice(1)] : [...alone, ...paired];
};

/** `follow` is whose line to draw in their group; the opening line otherwise. `sides` orders groups: negative is left. */
export const layoutFamily = (
  graph: FamilyGraph,
  options: { follow?: string[]; sides?: Map<string, number> } = {},
): FamilyLayout => {
  const positions = new Map<string, Point>();
  const roots: string[] = [];
  const drawnCouples = new Map<string, Couple & { childIds: string[] }>();
  const seen = new Set<string>();

  const anchorOf = (block: Block) => block.row.find((item) => item.id === block.id)!.x;

  const build = (id: string): Block => {
    seen.add(id);
    const couples = couplesOf(graph, id).filter((couple) => !drawnCouples.has(couple.key));
    for (const couple of couples) {
      drawnCouples.set(couple.key, couple);
    }
    const partners = couples.map((couple) => couple.b).filter((b): b is string => !!b && !seen.has(b));
    for (const partner of partners) {
      seen.add(partner);
    }
    const order = partners.length > 1 ? [partners[0], id, ...partners.slice(1)] : [id, ...partners];
    const row = order.map((rowId, index) => ({ id: rowId, x: index * COLUMN }));
    const block: Block = { id, row, children: [], left: [], right: [] };

    const right: number[] = [];
    const left: number[] = [];
    for (const childId of couples.flatMap((couple) => couple.childIds)) {
      if (seen.has(childId)) {
        continue;
      }
      const child = build(childId);
      let offset = 0;
      if (block.children.length > 0) {
        offset = Number.NEGATIVE_INFINITY;
        for (let depth = 0; depth < Math.min(right.length, child.left.length); depth++) {
          offset = Math.max(offset, right[depth] - child.left[depth] + COLUMN + SIBLING_GAP);
        }
      }
      block.children.push({ block: child, offset });
      for (let depth = 0; depth < child.right.length; depth++) {
        right[depth] = Math.max(right[depth] ?? Number.NEGATIVE_INFINITY, child.right[depth] + offset);
        left[depth] = Math.min(left[depth] ?? Number.POSITIVE_INFINITY, child.left[depth] + offset);
      }
    }

    if (block.children.length > 0) {
      const anchors = block.children.map(({ block: child, offset }) => offset + anchorOf(child));
      const childCenter = (anchors[0] + anchors.at(-1)!) / 2;
      const at = (rowId: string) => row.find((item) => item.id === rowId)!.x;
      const rowCenter = couples.length === 1 && partners[0] ? (at(id) + at(partners[0])) / 2 : at(id);
      for (const item of row) {
        item.x += childCenter - rowCenter;
      }
    }
    block.left = [row[0].x, ...left];
    block.right = [row.at(-1)!.x, ...right];
    return block;
  };
  const place = (block: Block, x: number, y: number) => {
    for (const item of block.row) {
      positions.set(item.id, { x: x + item.x, y });
    }
    for (const { block: child, offset } of block.children) {
      place(child, x + offset, y + ROW);
    }
  };

  const groups = componentsOf(graph);
  const ordered = groups
    .map((group, index) => ({
      group,
      order:
        index === 0 ? 0 : ([...group].map((id) => options.sides?.get(id)).find((side) => side !== undefined) ?? 0.5),
      index,
    }))
    .toSorted((m, n) => m.order - n.order || m.index - n.index);
  let cursor = 100;
  const rootByGroup = new Map<Set<string>, string>();
  for (const { group } of ordered) {
    const followed = options.follow?.find((id) => group.has(id));
    const root = followed ? topOf(graph, followed) : openingRoot(graph, group);
    rootByGroup.set(group, root);
    const block = build(root);
    const start = cursor - Math.min(...block.left);
    place(block, start, 100);
    cursor = start + Math.max(...block.right) + COLUMN + GROUP_GAP;
  }
  for (const group of groups) {
    roots.push(rootByGroup.get(group)!);
  }

  return { positions, roots, ...drawLines(graph, positions, [...drawnCouples.values()], new Set(roots)) };
};

const drawLines = (
  graph: FamilyGraph,
  positions: Map<string, Point>,
  couples: (Couple & { childIds: string[] })[],
  roots: Set<string>,
) => {
  const lines: FamilyLine[] = [];
  const hits: FamilyLayout['hits'] = [];
  const labels: FamilyLayout['labels'] = [];
  const laneOf = new Map<string, number>();
  for (const couple of couples) {
    const a = positions.get(couple.a);
    const b = couple.b ? positions.get(couple.b) : undefined;
    const first = a ?? b;
    if (!first) {
      continue;
    }
    const isPair = !!a && !!b;
    const middle = isPair ? (a.x + b.x) / 2 : first.x;
    const y = first.y;
    const children = couple.childIds.filter((id) => positions.has(id) && positions.get(id)!.y > y);
    if (isPair && a.y === b.y) {
      lines.push({
        key: `couple:${couple.key}`,
        d: `M${a.x} ${y} H${b.x}`,
        coupleKey: couple.key,
        ended: couple.ended,
        ids: [couple.a, couple.b!, ...children],
      });
      hits.push({
        key: `couple:${couple.key}`,
        d: `M${Math.min(a.x, b.x) + RADIUS} ${y} H${Math.max(a.x, b.x) - RADIUS}`,
        couple,
      });
      if (couple.label) {
        labels.push({ key: couple.key, x: middle, y: y - 15, text: couple.label });
      }
    }
    if (children.length === 0) {
      continue;
    }
    // Two couples of one person side by side: their lines turn at different heights.
    const lane = laneOf.get(couple.a) ?? 0;
    laneOf.set(couple.a, lane + 1);
    const bus = Math.min(...children.map((id) => positions.get(id)!.y)) - RADIUS - 28 - Math.min(lane, 2) * 11;
    for (const childId of children) {
      const point = positions.get(childId)!;
      const dx = point.x - middle;
      const radius = Math.min(16, Math.abs(dx) / 2);
      const side = Math.sign(dx);
      const turn = radius
        ? ` Q${middle} ${bus} ${middle + side * radius} ${bus} H${point.x - side * radius} Q${point.x} ${bus} ${point.x} ${bus + radius}`
        : '';
      lines.push({
        key: `child:${childId}`,
        d: `M${middle} ${y + (isPair ? 0 : RADIUS + 64)} V${bus - radius}${turn} V${point.y - RADIUS - 4}`,
        childId,
        ids: [childId],
      });
      hits.push({ key: `child:${childId}`, d: `M${point.x} ${bus} V${point.y - RADIUS - 8}`, childId });
    }
  }

  const extras: FamilyLayout['extras'] = [];
  const badges: FamilyLayout['badges'] = [];
  for (const childId of positions.keys()) {
    const far: string[] = [];
    for (const { parentId } of extraParentsOf(graph, childId)) {
      const from = positions.get(parentId);
      const to = positions.get(childId)!;
      const drop = from ? to.y - from.y : 0;
      if (!from || drop < ROW * 0.5 || drop > ROW * 1.1 || Math.abs(from.x - to.x) > EXTRA_MAX_WIDTH) {
        far.push(parentId);
        continue;
      }
      const side = from.x < to.x ? -1 : 1;
      const [sx, sy] = [from.x + side * 34, from.y + RADIUS + 56];
      const [ex, ey] = [to.x + side * 36, to.y - 24];
      extras.push({
        childId,
        parentId,
        d: `M${sx} ${sy} C${sx} ${sy + 74} ${ex + side * 64} ${ey - 46} ${ex + side * 6} ${ey}`,
        x: (sx + ex) / 2 + side * 24,
        y: (sy + ey) / 2 + 8,
      });
    }
    if (far.length > 0) {
      badges.push({ childId, parentIds: far });
    }
  }

  const sides = [...positions.keys()].filter((id) => {
    const parents = mainParentsOf(graph, id);
    return parents.length > 0 && !roots.has(id) && parents.every((parent) => !positions.has(parent));
  });
  return { lines, hits, labels, extras, badges, sides };
};
