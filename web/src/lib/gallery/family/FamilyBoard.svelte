<script lang="ts" module>
  import type { FamilyTreePersonResponseDto } from '@immich/sdk';
  import type { Placing } from './plan.ts';

  /** Somebody being dragged: from the board, or from the people list (`listed`, or `isBlank` for one to name). */
  export type FamilyDrag = {
    placing: Placing;
    pictureUrl?: string;
    /** Somebody from the people list; without it, somebody already on the board. */
    listed?: FamilyTreePersonResponseDto;
    isBlank?: boolean;
  };
</script>

<script lang="ts">
  import type { FamilyMemberResponseDto } from '@immich/sdk';
  import { Button, Icon, IconButton } from '@immich/ui';
  import {
    mdiAccountChild,
    mdiAccountHeart,
    mdiAccountMultiple,
    mdiAccountSupervisor,
    mdiArrowUp,
    mdiCrosshairsGps,
    mdiFitToScreenOutline,
    mdiMinus,
    mdiPlus,
  } from '@mdi/js';
  import { onMount, tick, type Snippet } from 'svelte';
  import { t, type Translations } from 'svelte-i18n';
  import { fade, fly } from 'svelte/transition';
  import FamilyPortrait from './FamilyPortrait.svelte';
  import { lifespan } from './dates.ts';
  import type { FamilyTreeManager } from './family-tree-manager.svelte.ts';
  import { lastName, mainAncestorsOf } from './graph.ts';
  import { RADIUS, type Couple } from './layout.ts';
  import { isBlocked, planRelations, relationAt, type RelationKind, type RelationPlan } from './plan.ts';
  import { getMemberPictureUrl } from './urls.ts';

  type At = { x: number; y: number };
  type Props = {
    manager: FamilyTreeManager;
    /** Set by the people list to start a drag. */
    drag?: FamilyDrag & { x: number; y: number };
    onRelate: (drag: FamilyDrag, targetId: string, kind: RelationKind, plan: RelationPlan) => void;
    onPlace: (drag: FamilyDrag, side: -1 | 1, at: At) => void;
    onAdd: (kind: RelationKind, at: At) => void;
    onChildLine: (childId: string, at: At) => void;
    onCoupleLine: (couple: Couple, at: At) => void;
    onBackground: () => void;
    empty?: Snippet<[{ isOver: boolean }]>;
    overlay?: Snippet;
  };

  let {
    manager,
    drag = $bindable(),
    onRelate,
    onPlace,
    onAdd,
    onChildLine,
    onCoupleLine,
    onBackground,
    empty,
    overlay,
  }: Props = $props();

  const FAR = 0.6;
  const MARGIN = 240;
  const HOLD_MS = 350;

  let view = $state<HTMLElement>();
  let width = $state(0);
  let height = $state(0);
  let scale = $state(1);
  let panX = $state(0);
  let panY = $state(0);
  let isPanning = $state(false);
  let isGliding = $state(false);
  let glideTimer: ReturnType<typeof setTimeout> | undefined;

  const layout = $derived(manager.layout);
  const graph = $derived(manager.graph);
  const positions = $derived(layout.positions);
  const isEmpty = $derived(graph.members.size === 0);
  const solo = $derived(manager.canEdit && graph.members.size === 1 ? [...graph.members.keys()][0] : undefined);
  const litFrom = $derived(manager.selectedId ?? manager.meId);
  const lit = $derived(
    litFrom === undefined ? new Set<string>() : new Set([litFrom, ...mainAncestorsOf(graph, litFrom)]),
  );
  const isFar = $derived(scale < FAR);

  const KINDS: Record<RelationKind, { label: Translations; icon: string }> = {
    parent: { label: 'family_parent', icon: mdiAccountSupervisor },
    partner: { label: 'partner', icon: mdiAccountHeart },
    child: { label: 'family_child', icon: mdiAccountChild },
    sibling: { label: 'family_sibling', icon: mdiAccountMultiple },
  };
  const ADD_ORDER: RelationKind[] = ['parent', 'partner', 'child', 'sibling'];
  const SEATS: { kind: RelationKind; dx: number; dy: number }[] = [
    { kind: 'parent', dx: -75, dy: -200 },
    { kind: 'parent', dx: 75, dy: -200 },
    { kind: 'partner', dx: 190, dy: 0 },
    { kind: 'child', dx: 0, dy: 200 },
    { kind: 'sibling', dx: -190, dy: 0 },
  ];
  const MENU: { kind: RelationKind; x: number; y: number; isLeft?: boolean }[] = [
    { kind: 'partner', x: 0, y: 22 },
    { kind: 'parent', x: 0, y: -84 },
    { kind: 'child', x: 0, y: 92 },
    { kind: 'sibling', x: -98, y: 0, isLeft: true },
    { kind: 'sibling', x: 98, y: 0 },
  ];

  const nameOf = (member: FamilyMemberResponseDto) =>
    member.isPlaceholder ? $t('family_unknown') : member.name || $t('family_unnamed');

  const isShown = (x: number, y: number) =>
    panX + x * scale > -MARGIN &&
    panX + x * scale < width + MARGIN &&
    panY + y * scale > -MARGIN &&
    panY + y * scale < height + MARGIN;
  // Only people near the viewport are in the DOM.
  const shown = $derived([...positions].filter(([id, point]) => graph.members.has(id) && isShown(point.x, point.y)));

  // ---------- viewport ----------

  const clampScale = (value: number) => Math.min(2, Math.max(0.15, value));
  const glide = () => {
    isGliding = true;
    clearTimeout(glideTimer);
    glideTimer = setTimeout(() => (isGliding = false), 420);
  };
  export const center = (id: string, newScale = scale) => {
    const point = positions.get(id);
    if (point) {
      glide();
      scale = newScale;
      panX = width / 2 - point.x * scale;
      panY = height / 2 - point.y * scale;
    }
  };
  export const showTop = (isAnimated = true) => {
    const root = layout.roots[0];
    const point = root === undefined ? undefined : positions.get(root);
    if (!point) {
      return;
    }
    if (isAnimated) {
      glide();
    }
    const rowXs = [...positions.values()].filter((other) => other.y === point.y).map((other) => other.x);
    const near = rowXs.filter((x) => Math.abs(x - point.x) <= 2 * RADIUS + 80);
    scale = 1;
    panX = width / 2 - (Math.min(...near) + Math.max(...near)) / 2;
    panY = 90 - point.y;
  };
  export const fit = () => {
    const points = [...positions.values()];
    if (points.length === 0) {
      return;
    }
    glide();
    const left = Math.min(...points.map(({ x }) => x)) - 90;
    const right = Math.max(...points.map(({ x }) => x)) + 90;
    const top = Math.min(...points.map(({ y }) => y)) - 60;
    const bottom = Math.max(...points.map(({ y }) => y)) + 110;
    const usable = height - 80;
    scale = clampScale(Math.min(width / (right - left), usable / (bottom - top), 1));
    panX = (width - (right - left) * scale) / 2 - left * scale;
    panY = (usable - (bottom - top) * scale) / 2 - top * scale + 6;
  };
  const zoom = (factor: number, x = width / 2, y = height / 2) => {
    const next = clampScale(scale * factor);
    panX = x - ((x - panX) * next) / scale;
    panY = y - ((y - panY) * next) / scale;
    scale = next;
  };
  export const reveal = async (id: string) => {
    await tick();
    const point = positions.get(id);
    if (!point) {
      return;
    }
    const x = panX + point.x * scale;
    const y = panY + point.y * scale;
    const clamp = (value: number, low: number, high: number) =>
      high < low ? (low + high) / 2 : Math.min(high, Math.max(low, value));
    const toX = clamp(x, 240, width - 240);
    const toY = clamp(y, 100, height - 260);
    if (toX !== x || toY !== y) {
      glide();
      panX += toX - x;
      panY += toY - y;
    }
  };
  /** Keeps somebody who stays still on screen while the layout shifts around them. */
  export const steady = async (change: () => Promise<boolean>): Promise<boolean> => {
    const before = new Map(positions);
    const isDone = await change();
    await tick();
    const anchor = [manager.selectedId, layout.roots[0], ...before.keys()].find(
      (id): id is string => id !== undefined && before.has(id) && positions.has(id),
    );
    if (anchor !== undefined) {
      panX -= (positions.get(anchor)!.x - before.get(anchor)!.x) * scale;
      panY -= (positions.get(anchor)!.y - before.get(anchor)!.y) * scale;
    } else if (positions.size > 0) {
      scale = 1;
      const [point] = positions.values();
      panX = width / 2 - point.x;
      panY = height / 2 - 60 - point.y;
    }
    const points = [...positions.values()];
    const isAnyVisible = points.some(
      ({ x, y }) =>
        panX + x * scale > 40 &&
        panX + x * scale < width - 40 &&
        panY + y * scale > 40 &&
        panY + y * scale < height - 40,
    );
    if (!isAnyVisible) {
      fit();
    }
    return isDone;
  };

  const onwheel = (event: WheelEvent) => {
    if ((event.target as HTMLElement).closest('[data-family-overlay]')) {
      return;
    }
    event.preventDefault();
    const box = view!.getBoundingClientRect();
    if (event.ctrlKey || event.metaKey) {
      zoom(Math.exp(-event.deltaY * 0.01), event.clientX - box.left, event.clientY - box.top);
    } else {
      panX -= event.deltaX;
      panY -= event.deltaY;
    }
  };
  onMount(() => {
    const element = view!;
    element.addEventListener('wheel', onwheel, { passive: false });
    return () => {
      element.removeEventListener('wheel', onwheel);
      clearTimeout(glideTimer);
      clearTimeout(holdTimer);
    };
  });
  let hasOpened = false;
  $effect(() => {
    if (!hasOpened && width > 0 && positions.size > 0) {
      hasOpened = true;
      showTop(false);
    }
  });

  // ---------- dragging ----------

  type Hover = {
    targetId?: string;
    kind?: RelationKind;
    plans?: Record<RelationKind, RelationPlan>;
    plan?: RelationPlan;
  };
  let hover = $state.raw<Hover>({});
  let isOver = $state(false);

  let press: { id?: string; x: number; y: number; hasMoved: boolean; canDrag: boolean } | undefined;
  let holdTimer: ReturnType<typeof setTimeout> | undefined;
  let isClickSwallowed = false;
  // Only read inside event handlers; nothing is drawn from it.
  // eslint-disable-next-line svelte/prefer-svelte-reactivity
  const pointers = new Map<number, At>();

  const dragOf = (id: string): FamilyDrag => {
    const member = graph.members.get(id)!;
    return {
      placing: { memberId: id, name: nameOf(member), isNew: false },
      pictureUrl: getMemberPictureUrl(manager.tree.id, member),
    };
  };

  const onpointerdown = (event: PointerEvent) => {
    const element = event.target as HTMLElement;
    isClickSwallowed = false;
    if (event.button !== 0 || element.closest('[data-family-overlay]')) {
      return;
    }
    const id = element.closest<HTMLElement>('[data-member-id]')?.dataset.memberId;
    const isTouch = event.pointerType === 'touch';
    press = { id, x: event.clientX, y: event.clientY, hasMoved: false, canDrag: manager.canEdit && !!id && !isTouch };
    pointers.set(event.pointerId, { x: event.clientX, y: event.clientY });
    // On touch a swipe pans, so a drag starts after a press and hold.
    clearTimeout(holdTimer);
    if (isTouch && id && manager.canEdit) {
      holdTimer = setTimeout(() => {
        if (press && !press.hasMoved && pointers.size === 1) {
          press.canDrag = true;
          press.hasMoved = true;
          isClickSwallowed = true;
          drag = { ...dragOf(id), x: press.x, y: press.y };
        }
      }, HOLD_MS);
    }
  };

  const findHover = (current: FamilyDrag, x: number, y: number): Hover => {
    const seat = document
      .elementsFromPoint(x, y)
      .find((element): element is HTMLElement => element instanceof HTMLElement && !!element.dataset.seat);
    if (seat && solo) {
      const plans = planRelations(graph, current.placing, solo);
      const kind = seat.dataset.seat as RelationKind;
      return { kind, plan: plans[kind] };
    }
    const box = view!.getBoundingClientRect();
    const offset = (id: string) => {
      const point = positions.get(id)!;
      return [x - box.left - (panX + point.x * scale), y - box.top - (panY + point.y * scale)] as const;
    };
    const reach = Math.max(26, (RADIUS + 4) * scale);
    const ids = [...positions.keys()];
    let targetId = ids.find((id) => id !== current.placing.memberId && Math.hypot(...offset(id)) < reach);
    const previous = hover.targetId;
    if (previous !== undefined && positions.has(previous)) {
      const [dx, dy] = offset(previous);
      const isStillNear = Math.abs(dx) < 150 && Math.abs(dy) < 150;
      const isOther = targetId !== undefined && targetId !== previous && Math.hypot(...offset(targetId)) <= reach * 0.6;
      if (isStillNear && !isOther) {
        targetId = previous;
      }
    }
    if (targetId === undefined) {
      return {};
    }
    const [dx, dy] = offset(targetId);
    const kind = relationAt(dx, dy, Math.max(34, RADIUS * scale));
    const plans = targetId === previous && hover.plans ? hover.plans : planRelations(graph, current.placing, targetId);
    return { targetId, kind, plans, plan: plans[kind] };
  };

  const onDragMove = (event: PointerEvent) => {
    const box = view!.getBoundingClientRect();
    isOver =
      event.clientX > box.left && event.clientX < box.right && event.clientY > box.top && event.clientY < box.bottom;
    drag = { ...drag!, x: event.clientX, y: event.clientY };
    hover = isOver ? findHover(drag, event.clientX, event.clientY) : {};
    if (isOver && !isEmpty && hover.targetId === undefined) {
      const edge = 36;
      panX += event.clientX < box.left + edge ? 10 : event.clientX > box.right - edge ? -10 : 0;
      panY += event.clientY < box.top + edge ? 10 : event.clientY > box.bottom - edge ? -10 : 0;
    }
  };

  const onpointermove = (event: PointerEvent) => {
    if (drag) {
      onDragMove(event);
      return;
    }
    const last = pointers.get(event.pointerId);
    if (!press || !last) {
      return;
    }
    if (!press.hasMoved) {
      if (Math.hypot(event.clientX - press.x, event.clientY - press.y) < 6) {
        return;
      }
      press.hasMoved = true;
      isClickSwallowed = true;
      clearTimeout(holdTimer);
      if (press.id && press.canDrag && pointers.size === 1) {
        drag = { ...dragOf(press.id), x: event.clientX, y: event.clientY };
        onDragMove(event);
        return;
      }
      isPanning = true;
    }
    if (pointers.size === 2) {
      const box = view!.getBoundingClientRect();
      const before = [...pointers.values()];
      const after = [...pointers].map(([id, point]) =>
        id === event.pointerId ? { x: event.clientX, y: event.clientY } : point,
      );
      const distance = ([a, b]: At[]) => Math.hypot(a.x - b.x, a.y - b.y) || 1;
      zoom(
        distance(after) / distance(before),
        (after[0].x + after[1].x) / 2 - box.left,
        (after[0].y + after[1].y) / 2 - box.top,
      );
    } else {
      panX += event.clientX - last.x;
      panY += event.clientY - last.y;
    }
    pointers.set(event.pointerId, { x: event.clientX, y: event.clientY });
  };

  const resetDrag = () => {
    drag = undefined;
    hover = {};
    isOver = false;
  };

  const onpointerup = (event: PointerEvent) => {
    pointers.delete(event.pointerId);
    clearTimeout(holdTimer);
    isPanning = false;
    press = undefined;
    const dropped = drag;
    const { plan, kind, targetId } = hover;
    const wasOver = isOver;
    resetDrag();
    if (!dropped) {
      return;
    }
    if (plan && kind) {
      onRelate(dropped, targetId ?? solo!, kind, plan);
      return;
    }
    if (wasOver && dropped.placing.isNew) {
      const box = view!.getBoundingClientRect();
      const root = layout.roots[0];
      const rootX = root === undefined ? width / 2 : panX + positions.get(root)!.x * scale;
      const x = event.clientX - box.left;
      onPlace(dropped, x < rootX ? -1 : 1, { x, y: event.clientY - box.top });
    }
  };

  const onpointercancel = () => {
    pointers.clear();
    clearTimeout(holdTimer);
    isPanning = false;
    press = undefined;
    resetDrag();
  };

  const onkeydown = (event: KeyboardEvent) => {
    // Only a click that belongs to the drag is swallowed, never one made with the keyboard.
    isClickSwallowed = false;
    if (event.key === 'Escape' && drag) {
      event.preventDefault();
      onpointercancel();
    }
  };

  const positionOf = (event: MouseEvent): At => {
    const box = view!.getBoundingClientRect();
    return { x: event.clientX - box.left, y: event.clientY - box.top };
  };
  const nodePosition = (id: string): At => {
    const point = positions.get(id)!;
    return { x: panX + point.x * scale, y: panY + (point.y + RADIUS + 60) * scale };
  };
  export const positionUnder = (id: string): At | undefined => (positions.has(id) ? nodePosition(id) : undefined);

  const onclick = (event: MouseEvent) => {
    if (isClickSwallowed) {
      isClickSwallowed = false;
      return;
    }
    const element = event.target as Element;
    if (element.closest('[data-family-overlay]')) {
      return;
    }
    const id = element.closest<HTMLElement>('[data-member-id]')?.dataset.memberId;
    if (id !== undefined) {
      manager.select(manager.selectedId === id ? undefined : id);
      onBackground();
      if (manager.selectedId !== undefined) {
        void reveal(id);
      }
      return;
    }
    const hit = element.closest<SVGElement>('[data-hit]')?.dataset.hit;
    const line = hit === undefined ? undefined : layout.hits.find((item) => item.key === hit);
    if (line?.childId && manager.canEdit) {
      onChildLine(line.childId, positionOf(event));
      return;
    }
    if (line?.couple && manager.canEdit && line.couple.partnershipIds.length > 0) {
      onCoupleLine(line.couple, positionOf(event));
      return;
    }
    const extra = element.closest<SVGElement>('[data-extra]')?.dataset.extra;
    if (extra !== undefined && manager.canEdit) {
      onChildLine(extra, positionOf(event));
      return;
    }
    manager.select(undefined);
    onBackground();
  };

  const sentence = $derived.by(() => {
    if (!drag || !isOver || isEmpty) {
      return;
    }
    const message = hover.plan && (isBlocked(hover.plan) ? hover.plan.blocked : hover.plan.say);
    if (message) {
      const target = hover.targetId ?? solo;
      const unknown = target !== undefined && graph.members.get(target)?.isPlaceholder;
      const values = { ...message.values, ...(unknown && { target: $t('family_unknown_person') }) };
      return $t(message.key as Translations, { values });
    }
    return $t(drag.placing.isNew ? 'family_drop_hint_new' : 'family_drop_hint_board');
  });
  const isRefused = $derived(!!hover.plan && isBlocked(hover.plan));
  const isLeftHalf = $derived.by(() => {
    if (!drag || hover.targetId === undefined || !view) {
      return false;
    }
    const point = positions.get(hover.targetId);
    return !!point && drag.x - view.getBoundingClientRect().left < panX + point.x * scale;
  });
</script>

<svelte:window {onpointermove} {onpointerup} {onpointercancel} {onkeydown} />

<!-- The people on the board are buttons; the background only pans and clears the selection. -->
<!-- svelte-ignore a11y_no_static_element_interactions, a11y_click_events_have_key_events -->
<div
  bind:this={view}
  bind:clientWidth={width}
  bind:clientHeight={height}
  class="relative min-w-0 flex-1 touch-none overflow-hidden select-none {isPanning ? 'cursor-grabbing' : 'cursor-grab'}"
  data-testid="family-board"
  {onpointerdown}
  {onclick}
>
  <div
    class="absolute inset-s-0 top-0 origin-top-left {isGliding && !isPanning && !drag ? 'gliding' : ''}"
    style="transform:translate({panX}px,{panY}px) scale({scale})"
  >
    <svg class="pointer-events-none absolute overflow-visible" width="1" height="1" aria-hidden="true">
      {#each layout.lines as line (line.key)}
        {const isLit = $derived(line.childId ? lit.has(line.childId) : line.ids.slice(2).some((id) => lit.has(id)))}
        <path
          d={line.d}
          fill="none"
          stroke-width={isLit ? 2.5 : 1.75}
          stroke-linecap="round"
          stroke-dasharray={line.ended ? '3 6' : undefined}
          class={isLit ? 'line-lit' : 'line'}
        />
      {/each}
      {#each layout.extras as extra (extra.childId + extra.parentId)}
        {const isLit = $derived(manager.selectedId === extra.childId || manager.selectedId === extra.parentId)}
        <path
          d={extra.d}
          fill="none"
          stroke-width="2"
          stroke-linecap="round"
          stroke-dasharray="2 6"
          class={isLit ? 'line-lit' : 'line'}
        />
        <path d={extra.d} data-extra={extra.childId} class="hit {manager.canEdit ? 'hit-active' : ''}" />
      {/each}
      {#each layout.hits as hit (hit.key)}
        <path d={hit.d} data-hit={hit.key} class="hit {manager.canEdit ? 'hit-active' : ''}" />
      {/each}
    </svg>

    {#if !isFar}
      {#each layout.labels as label (label.key)}
        {#if isShown(label.x, label.y)}
          <span
            class="pointer-events-none absolute -translate-1/2 text-xs whitespace-nowrap text-gray-500 tabular-nums dark:text-gray-400"
            style="left:{label.x}px;top:{label.y}px"
          >
            {label.text}
          </span>
        {/if}
      {/each}
      {#each layout.extras as extra (extra.childId + extra.parentId)}
        {const kind = $derived(
          graph.parentsByChild.get(extra.childId)?.find((edge) => edge.parentId === extra.parentId)?.kind,
        )}
        {#if kind && isShown(extra.x, extra.y)}
          <span
            class="pointer-events-none absolute -translate-1/2 bg-light px-1 text-xs whitespace-nowrap text-gray-500 dark:text-gray-400"
            style="left:{extra.x}px;top:{extra.y}px"
          >
            {$t(`family_kind_${kind}`)}
          </span>
        {/if}
      {/each}
    {/if}

    {#each shown as [id, point] (id)}
      {const person = $derived(graph.members.get(id)!)}
      {const years = $derived(lifespan(person))}
      <button
        type="button"
        data-member-id={id}
        data-testid="family-member"
        aria-pressed={manager.selectedId === id}
        class="absolute flex w-36 flex-col items-center rounded-2xl outline-offset-4 {drag?.placing.memberId === id
          ? 'opacity-30'
          : ''} {manager.canEdit ? 'cursor-grab' : 'cursor-pointer'}"
        style="left:{point.x - 72}px;top:{point.y - RADIUS}px"
      >
        <FamilyPortrait
          name={person.name}
          url={getMemberPictureUrl(manager.tree.id, person)}
          isPlaceholder={person.isPlaceholder}
          isDeceased={person.isDeceased || !!person.died}
          class="size-20 text-2xl ring-4 transition-shadow {manager.selectedId === id ? 'ring-primary' : 'ring-light'}"
        />
        <span
          class="mt-2.5 bg-light px-1 text-center leading-tight font-medium {isFar ? 'text-lg' : 'text-sm'}
            {person.isPlaceholder ? 'text-gray-500' : person.isMe ? 'text-primary' : 'text-dark'}"
        >
          {person.isMe ? $t('family_name_you', { values: { name: nameOf(person) } }) : nameOf(person)}
        </span>
        {#if !isFar && years.key !== 'family_years_unknown'}
          <span class="bg-light px-1 text-xs text-gray-500 tabular-nums dark:text-gray-400">
            {$t(years.key as Translations, { values: years.values })}
          </span>
        {/if}
      </button>
    {/each}

    {#each layout.badges as badge (badge.childId)}
      {const point = $derived(positions.get(badge.childId)!)}
      <button
        type="button"
        data-family-overlay
        class="absolute z-5 -translate-x-1/2 rounded-full border border-gray-200 bg-light px-2 py-0.5 text-xs font-medium whitespace-nowrap text-gray-600 shadow-sm hover:border-primary hover:text-primary dark:border-gray-700 dark:text-gray-300"
        style="left:{point.x + 44}px;top:{point.y - RADIUS - 4}px"
        onclick={() => {
          manager.select(badge.parentIds[0]);
          void tick().then(() => center(badge.parentIds[0]));
        }}
      >
        {$t('family_more_parents', { values: { count: badge.parentIds.length } })}
      </button>
    {/each}

    {#each layout.sides as id (id)}
      {const point = $derived(positions.get(id)!)}
      <span
        data-family-overlay
        class="absolute -translate-x-1/2"
        style="left:{point.x}px;top:{point.y - RADIUS - 42}px"
      >
        <Button
          size="tiny"
          shape="round"
          variant="outline"
          color="secondary"
          leadingIcon={mdiArrowUp}
          class="whitespace-nowrap"
          onclick={() => {
            if (manager.hidden.includes(id)) {
              manager.showFamily(id);
            } else {
              manager.followLine(id);
            }
            void tick().then(() => center(id));
          }}
        >
          {$t('family_side', {
            values: {
              name: lastName(graph.members.get(id)?.name ?? '') || $t('family_unnamed'),
              count: mainAncestorsOf(graph, id).size,
            },
          })}
        </Button>
      </span>
    {/each}

    {#if solo && positions.has(solo) && hover.targetId === undefined}
      {const point = $derived(positions.get(solo)!)}
      <svg
        class="seat-lines pointer-events-none absolute overflow-visible"
        width="1"
        height="1"
        fill="none"
        stroke-width="2"
        stroke-dasharray="3 7"
        stroke-linecap="round"
        aria-hidden="true"
      >
        <path
          transform="translate({point.x} {point.y})"
          d="M-35 -200 H35 M0 -200 V-46 M46 0 H150 M0 100 V160 M0 -100 H-174 Q-190 -100 -190 -84 V-42"
        />
      </svg>
      {#each SEATS as seat, index (index)}
        <button
          type="button"
          data-family-overlay
          data-seat={seat.kind}
          data-testid="family-seat"
          class="group absolute flex w-28 -translate-x-1/2 flex-col items-center"
          style="left:{point.x + seat.dx}px;top:{point.y + seat.dy - 36}px"
          onclick={(event) => {
            manager.select(solo);
            onAdd(seat.kind, positionOf(event));
          }}
        >
          <span
            class="flex size-18 items-center justify-center rounded-full border-2 border-dashed border-gray-300 bg-light text-gray-500 transition-colors group-hover:border-primary group-hover:text-primary dark:border-gray-700"
            class:seat-over={hover.kind === seat.kind && !!drag}
          >
            <Icon icon={mdiPlus} size="1.4rem" aria-hidden />
          </span>
          <span class="mt-1 bg-light px-1 text-sm text-gray-500 group-hover:text-primary dark:text-gray-400">
            {$t(KINDS[seat.kind].label)}
          </span>
        </button>
      {/each}
    {:else if manager.canEdit && !drag && manager.selectedId !== undefined && positions.has(manager.selectedId)}
      {const point = $derived(positions.get(manager.selectedId)!)}
      <div
        data-family-overlay
        in:fly={{ y: -6, duration: 160 }}
        class="absolute z-10"
        style="left:{point.x}px;top:{point.y + RADIUS + ((manager.selected?.name.length ?? 0) > 18 ? 70 : 56)}px"
      >
        <div
          class="flex -translate-x-1/2 items-center rounded-full border border-gray-200 bg-light p-1 shadow-lg dark:border-gray-700 dark:bg-gray-800"
          style="scale:{1 / Math.max(0.5, Math.min(1, scale))}"
          role="toolbar"
          aria-label={$t('family_add_relative')}
        >
          {#each ADD_ORDER as kind (kind)}
            <Button
              size="tiny"
              shape="round"
              variant="ghost"
              leadingIcon={KINDS[kind].icon}
              onclick={(event: MouseEvent) => onAdd(kind, positionOf(event))}
            >
              {$t(KINDS[kind].label)}
            </Button>
          {/each}
        </div>
      </div>
    {/if}

    {#if drag && hover.targetId !== undefined && hover.plans && positions.has(hover.targetId)}
      {const point = $derived(positions.get(hover.targetId)!)}
      {const target = $derived(graph.members.get(hover.targetId)!)}
      <div
        class="pointer-events-none absolute z-20"
        style="left:{point.x}px;top:{point.y}px;scale:{Math.max(1, 0.8 / scale)}"
        in:fade={{ duration: 110 }}
        data-testid="family-drop-menu"
      >
        <span class="veil absolute size-60 -translate-1/2 rounded-full bg-light"></span>
        <span class="absolute -translate-1/2">
          <FamilyPortrait
            name={target.name}
            url={getMemberPictureUrl(manager.tree.id, target)}
            isPlaceholder={target.isPlaceholder}
            class="size-20 text-2xl"
          />
        </span>
        {#each MENU as item (item.x + ':' + item.y)}
          {const isOn = $derived(
            hover.kind === item.kind && (item.kind !== 'sibling' || isLeftHalf === (item.isLeft === true)),
          )}
          {const isOff = $derived(isBlocked(hover.plans[item.kind]))}
          <span
            class="absolute flex -translate-1/2 items-center gap-1 rounded-full px-3 py-1.5 text-sm font-medium whitespace-nowrap shadow-md transition-[scale,background-color,color] duration-150
              {isOn
              ? `scale-110 text-light ${isOff ? 'bg-danger' : 'bg-primary'}`
              : 'border border-gray-200 bg-light text-dark dark:border-gray-700 dark:bg-gray-800'}
              {isOff && !isOn ? 'opacity-45' : ''}"
            style="left:{item.x}px;top:{item.y}px"
          >
            <Icon icon={KINDS[item.kind].icon} size="1rem" aria-hidden />
            {item.kind === 'partner' && target.isPlaceholder ? $t('family_this_is_them') : $t(KINDS[item.kind].label)}
          </span>
        {/each}
      </div>
    {/if}
  </div>

  {#if isEmpty}
    {@render empty?.({ isOver: !!drag && isOver })}
  {:else}
    <div
      data-family-overlay
      class="absolute inset-e-4 bottom-4 flex items-center rounded-full border border-gray-200 bg-light p-1 shadow-md dark:border-gray-700 dark:bg-gray-900"
    >
      <IconButton
        icon={mdiArrowUp}
        aria-label={$t('family_top_of_tree')}
        shape="round"
        variant="ghost"
        color="secondary"
        size="small"
        onclick={() => showTop()}
      />
      {#if manager.meId !== undefined}
        <IconButton
          icon={mdiCrosshairsGps}
          aria-label={$t('family_find_me')}
          shape="round"
          variant="ghost"
          color="secondary"
          size="small"
          onclick={() => {
            const id = manager.meId!;
            if (!positions.has(id)) {
              manager.followLine(id);
            }
            void tick().then(() => center(id, 1));
          }}
        />
      {/if}
      <IconButton
        icon={mdiFitToScreenOutline}
        aria-label={$t('family_whole_tree')}
        shape="round"
        variant="ghost"
        color="secondary"
        size="small"
        onclick={fit}
      />
      <span class="mx-1 h-5 w-px bg-gray-200 dark:bg-gray-700"></span>
      <IconButton
        icon={mdiMinus}
        aria-label={$t('family_zoom_out')}
        shape="round"
        variant="ghost"
        color="secondary"
        size="small"
        onclick={() => {
          glide();
          zoom(0.8);
        }}
      />
      <IconButton
        icon={mdiPlus}
        aria-label={$t('family_zoom_in')}
        shape="round"
        variant="ghost"
        color="secondary"
        size="small"
        onclick={() => {
          glide();
          zoom(1.25);
        }}
      />
    </div>
  {/if}

  {@render overlay?.()}
</div>

{#if drag}
  <div
    class="pointer-events-none fixed z-50 -translate-1/2"
    style="left:{drag.x + (hover.targetId === undefined ? 0 : 34)}px;top:{drag.y +
      (hover.targetId === undefined ? 0 : 34)}px"
  >
    <FamilyPortrait
      name={drag.placing.name}
      url={drag.pictureUrl}
      class="{hover.targetId === undefined ? 'size-16' : 'size-9 opacity-80'} text-lg shadow-lg ring-4 ring-light"
    />
  </div>
  {#if sentence}
    <div
      class="pointer-events-none fixed z-50 max-w-96 rounded-xl px-3 py-2 text-sm font-medium shadow-lg {isRefused
        ? 'bg-danger text-light'
        : 'bg-dark text-light'}"
      style="left:{Math.max(8, Math.min(innerWidth - 320, drag.x + 44))}px;top:{drag.y +
        (hover.targetId === undefined ? 16 : 64)}px"
      role="status"
      data-testid="family-drop-sentence"
    >
      {sentence}
    </div>
  {/if}
{/if}

<style>
  .gliding {
    transition: transform 400ms var(--ease-settle);
  }
  @media (prefers-reduced-motion: reduce) {
    .gliding {
      transition: none;
    }
  }
  .line,
  .seat-lines {
    stroke: color-mix(in srgb, var(--immich-ui-muted) 42%, transparent);
  }
  .line-lit {
    stroke: var(--immich-ui-primary-500);
  }
  .hit {
    fill: none;
    stroke: transparent;
    stroke-width: 24;
    stroke-linecap: round;
  }
  .hit-active {
    pointer-events: stroke;
    cursor: pointer;
  }
  .hit-active:hover {
    stroke: color-mix(in srgb, var(--immich-ui-primary-500) 18%, transparent);
  }
  .veil {
    box-shadow: 0 0 0 4000px color-mix(in srgb, var(--immich-ui-light) 62%, transparent);
  }
  .seat-over {
    border-color: var(--immich-ui-primary-500);
    color: var(--immich-ui-primary-500);
  }
</style>
