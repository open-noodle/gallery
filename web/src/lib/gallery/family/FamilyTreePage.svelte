<script lang="ts">
  import UserPageLayout from '#lib/components/layouts/UserPageLayout.svelte';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { Route } from '#lib/route.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import {
    FamilyPartnershipStatus,
    FamilyOperationType as Op,
    deleteFamilyTree,
    getFamilySelf,
    getFamilyTreePeople,
    getFamilyTrees,
    setFamilySelf,
    unshareFamilyTreeWithUser,
    type FamilyOperationDto,
    type FamilyParentKind,
    type FamilyTreePersonResponseDto,
    type FamilyTreeResponseDto,
    type FamilyTreeSummaryResponseDto,
  } from '@immich/sdk';
  import { Button, ContextMenuButton, Field, Icon, IconButton, Input, modalManager, toastManager } from '@immich/ui';
  import {
    mdiAccountGroupOutline,
    mdiAccountMultiple,
    mdiAccountPlus,
    mdiArrowLeft,
    mdiCheck,
    mdiChevronDown,
    mdiDeleteOutline,
    mdiDotsVertical,
    mdiExitToApp,
    mdiFamilyTree,
    mdiLinkVariantOff,
    mdiLockOutline,
    mdiMagnify,
    mdiPencilOutline,
    mdiPlus,
    mdiShareVariantOutline,
    mdiUndo,
  } from '@mdi/js';
  import { debounce } from 'lodash-es';
  import { onDestroy, tick } from 'svelte';
  import { t, type Translations } from 'svelte-i18n';
  import { fade, fly } from 'svelte/transition';
  import { beforeNavigate, goto } from '$app/navigation';
  import FamilyAddBox from './FamilyAddBox.svelte';
  import FamilyBoard, { type FamilyDrag } from './FamilyBoard.svelte';
  import FamilyCopyChoice from './FamilyCopyChoice.svelte';
  import FamilyDetails from './FamilyDetails.svelte';
  import FamilyPeopleList from './FamilyPeopleList.svelte';
  import FamilyPortrait from './FamilyPortrait.svelte';
  import FamilyShareModal from './FamilyShareModal.svelte';
  import FamilyTreeModal from './FamilyTreeModal.svelte';
  import { lifespan, parseFamilyDate } from './dates.ts';
  import { FamilyTreeManager } from './family-tree-manager.svelte.ts';
  import { firstName, mainParentsOf, parentsOf } from './graph.ts';
  import type { Couple } from './layout.ts';
  import { newPersonOf, profileRef } from './people.ts';
  import {
    addPersonOperation,
    isBlocked,
    newId,
    planRelations,
    splitsTree,
    type FollowUp,
    type NewPerson,
    type RelationKind,
    type RelationPlan,
  } from './plan.ts';
  import { getMemberPictureUrl, getProfileThumbnailUrl } from './urls.ts';

  type Props = { tree: FamilyTreeResponseDto; spaceId?: string; spaceName?: string };
  let { tree, spaceId, spaceName = '' }: Props = $props();

  // The page is keyed by tree id, so one manager serves one tree for its whole life.
  // svelte-ignore state_referenced_locally
  const manager = new FamilyTreeManager(tree);
  const graph = $derived(manager.graph);

  type At = { x: number; y: number };
  type Popover = At &
    (
      | { type: 'add'; kind: RelationKind; targetId: string }
      | { type: 'add-loose'; isNameOnly?: boolean; side?: -1 | 1 }
      | { type: 'name'; targetId: string; kind: RelationKind; plan: RelationPlan }
      | { type: 'choose'; person: FamilyTreePersonResponseDto; onChoose: (person: NewPerson) => void }
      | { type: 'child'; childId: string }
      | { type: 'couple'; couple: Couple }
      | { type: 'remove'; id: string }
      | { type: 'find' }
      | { type: 'photo'; id: string }
      | { type: 'follow-up'; step: FollowUp }
    );
  let popover = $state.raw<Popover>();
  let drag = $state<FamilyDrag & { x: number; y: number }>();
  let board = $state<FamilyBoard>();
  let boardWidth = $state(0);
  let boardHeight = $state(0);
  let isListOpen = $state(true);
  let isSwitching = $state(false);
  let trees = $state.raw<FamilyTreeSummaryResponseDto[]>([]);
  let query = $state('');
  let photoPeople = $state.raw<FamilyTreePersonResponseDto[]>([]);

  const POPOVER_WIDTH = 320;
  const clamp = ({ x, y }: At): At => ({
    x: Math.max(12, Math.min(boardWidth - POPOVER_WIDTH - 12, x)),
    y: Math.max(12, Math.min(Math.max(12, boardHeight - 380), y)),
  });
  const inView = ({ x, y }: At): At => clamp({ x: x - 60, y: y + 14 });
  // Clamped again as the board narrows, which it does when the details open beside it.
  const shownAt = $derived(popover ? clamp(popover) : { x: 0, y: 0 });
  const focusInput = (node: HTMLElement) => {
    const before = document.activeElement;
    (node.querySelector('input') ?? node).focus();
    // Back to where the question came from, unless something else took the focus meanwhile.
    return () => {
      if (node.contains(document.activeElement) && before instanceof HTMLElement && before.isConnected) {
        before.focus();
      }
    };
  };
  const corner = (): At => ({ x: Math.max(12, boardWidth - POPOVER_WIDTH - 12), y: 12 });
  const open = (next: Popover) => {
    isSwitching = false;
    popover = next;
  };
  const close = () => {
    popover = undefined;
    isSwitching = false;
  };

  const nameOf = (id: string) => {
    const member = graph.members.get(id);
    return member?.isPlaceholder ? $t('family_unknown') : member?.name || $t('family_unnamed');
  };
  const short = (id: string) => firstName(graph.members.get(id)?.name ?? '') || nameOf(id);

  // ---------- changes ----------

  const undo = async () => {
    close();
    await board?.steady(() => manager.undo());
  };
  const notify = (message: string) =>
    toastManager.primary(
      { description: message, button: { label: $t('undo'), color: 'secondary', onclick: () => void undo() } },
      { timeout: 4000 },
    );
  const apply = async (operations: FamilyOperationDto[], message?: string): Promise<boolean> => {
    close();
    const isDone = await (board?.steady(() => manager.apply(operations)) ?? manager.apply(operations));
    if (isDone && message) {
      notify(message);
    }
    return isDone;
  };

  const askNext = async (step: FollowUp | undefined) => {
    if (!step) {
      return;
    }
    await tick();
    const id = step.type === 'second-parent' ? step.memberId : step.childId;
    const at = board?.positionUnder(id) ?? corner();
    open({ type: 'follow-up', step, ...inView(at) });
  };

  /** A drop or an add: the person if they are new, then the relationship, as one change. */
  const relate = async (memberId: string, person: NewPerson | undefined, plan: RelationPlan) => {
    if (isBlocked(plan)) {
      toastManager.warning($t(plan.blocked.key as Translations, { values: plan.blocked.values }));
      return;
    }
    const operations = person ? [addPersonOperation(memberId, person), ...plan.operations] : plan.operations;
    const say = person ? undefined : $t(plan.say.key as Translations, { values: plan.say.values });
    if (await apply(operations, say)) {
      manager.select(memberId);
      void board?.reveal(memberId);
      await askNext(plan.followUp);
    }
  };
  const placeLoose = async (person: NewPerson, side: -1 | 1 = 1, memberId = newId()) => {
    if (graph.members.size > 0) {
      manager.rememberSide(memberId, side);
    }
    if (await apply([addPersonOperation(memberId, person)])) {
      manager.select(memberId);
      void board?.reveal(memberId);
    }
  };

  /** Somebody from the people list who is also in another tree: ask before adding. */
  const chooseIfKnown = (person: FamilyTreePersonResponseDto, at: At, onChoose: (person: NewPerson) => void) => {
    if (person.matches.length > 0) {
      open({ type: 'choose', person, onChoose, ...inView(at) });
    } else {
      onChoose(newPersonOf(person));
    }
  };

  const onRelate = (dropped: FamilyDrag, targetId: string, kind: RelationKind, plan: RelationPlan) => {
    if (isBlocked(plan)) {
      toastManager.warning($t(plan.blocked.key as Translations, { values: plan.blocked.values }));
      return;
    }
    const at = board?.positionUnder(targetId) ?? corner();
    if (dropped.isBlank) {
      open({ type: 'name', targetId, kind, plan, ...inView(at) });
      return;
    }
    if (dropped.listed) {
      chooseIfKnown(dropped.listed, at, (person) => void relate(dropped.placing.memberId, person, plan));
    } else {
      void relate(dropped.placing.memberId, undefined, plan);
    }
  };
  const onPlace = (dropped: FamilyDrag, side: -1 | 1, at: At) => {
    if (dropped.isBlank) {
      open({ type: 'add-loose', isNameOnly: true, side, ...inView(at) });
    } else if (dropped.listed) {
      chooseIfKnown(dropped.listed, at, (person) => void placeLoose(person, side, dropped.placing.memberId));
    }
  };
  const addRelative = (person: NewPerson, targetId: string, kind: RelationKind) => {
    const memberId = newId();
    const plan = planRelations(graph, { memberId, name: person.name, isNew: true }, targetId)[kind];
    void relate(memberId, person, plan);
  };

  const onRemove = (id: string) => {
    if (splitsTree(graph, id)) {
      open({ type: 'remove', id, ...inView({ x: boardWidth - POPOVER_WIDTH, y: boardHeight / 2 - 120 }) });
    } else {
      void remove(id, false);
    }
  };
  const remove = (id: string, keepPlace: boolean) => {
    const name = nameOf(id);
    return apply(
      [{ type: Op.PersonRemove, memberId: id, version: graph.members.get(id)?.version, keepPlace }],
      $t(keepPlace ? 'family_person_place_kept' : 'family_person_removed', { values: { name } }),
    );
  };

  const go = (id: string) => {
    close();
    manager.select(id);
    void tick().then(() => board?.center(id));
  };

  // ---------- me, photos, portrait ----------

  const startWithMe = async () => {
    try {
      const { profile } = await getFamilySelf();
      if (!profile) {
        await pickMe();
        return;
      }
      const people = await getFamilyTreePeople({ id: manager.tree.id });
      const person = people.find((item) => item.profile.id === profile.id);
      if (person) {
        chooseIfKnown({ ...person, name: person.name || authManager.user.name || '' }, corner(), (asNew) => {
          void placeLoose(asNew);
        });
      } else {
        await placeLoose({ type: 'profile', name: authManager.user.name ?? '', profile: profileRef(profile) });
      }
    } catch (error) {
      handleError(error, $t('family_unable_to_save'));
    }
  };
  let isPickingMe = $state(false);
  const pickMe = async () => {
    isPickingMe = true;
    query = '';
    photoPeople = await getFamilyTreePeople({ id: manager.tree.id, spaceId });
    open({ type: 'photo', id: '', ...corner() });
  };
  const setMe = async (profile: FamilyTreePersonResponseDto['profile']) => {
    try {
      await setFamilySelf({ familySelfUpdateDto: { profile: profileRef(profile) } });
    } catch (error) {
      handleError(error, $t('family_unable_to_save'));
    }
  };
  const onSetMe = async (id: string) => {
    const profile = graph.members.get(id)?.profile;
    if (profile) {
      await setMe(profile);
      await manager.reload();
    }
  };
  const openPhoto = async (id: string) => {
    isPickingMe = false;
    query = '';
    try {
      photoPeople = await getFamilyTreePeople({ id: manager.tree.id, spaceId });
      open({ type: 'photo', id, ...inView({ x: boardWidth - POPOVER_WIDTH, y: 40 }) });
    } catch (error) {
      handleError(error, $t('family_unable_to_load_people'));
    }
  };
  const shownPhotoPeople = $derived(
    photoPeople.filter((person) => person.name.toLowerCase().includes(query.trim().toLowerCase())).slice(0, 8),
  );
  // The server answers with the first people only, so a name further down the list has to be asked for.
  let photoRequest = 0;
  const searchPhotoPeople = debounce(async (text: string) => {
    const current = ++photoRequest;
    const found = await getFamilyTreePeople({ id: manager.tree.id, spaceId, query: text.trim() || undefined }).catch(
      () => photoPeople,
    );
    if (current === photoRequest) {
      photoPeople = found;
    }
  }, 200);
  onDestroy(() => searchPhotoPeople.cancel());
  const pickPhoto = async (person: FamilyTreePersonResponseDto, id: string) => {
    if (isPickingMe) {
      await setMe(person.profile);
      const me = { ...person, name: person.name || authManager.user.name || '' };
      chooseIfKnown(me, corner(), (asNew) => void placeLoose(asNew));
      return;
    }
    const member = graph.members.get(id);
    await apply([
      { type: Op.PhotoLink, memberId: id, version: member?.version, profile: profileRef(person.profile) },
      ...(member && !member.name && person.name
        ? [{ type: Op.PersonUpdate, memberId: id, version: member.version, name: person.name }]
        : []),
      ...(member && !member.born && person.birthDate
        ? [{ type: Op.PersonUpdate, memberId: id, version: member.version, born: person.birthDate }]
        : []),
    ]);
  };

  // ---------- couples ----------

  const couplePartnership = $derived.by(() => {
    if (popover?.type !== 'couple') {
      return;
    }
    const id = popover.couple.partnershipIds.at(-1);
    return graph.partnerships.find((edge) => edge.id === id);
  });
  const saveCouple = (field: 'startDate' | 'endDate', event: Event) => {
    const edge = couplePartnership;
    const date = parseFamilyDate((event.currentTarget as HTMLInputElement).value);
    if (!edge) {
      return;
    }
    if (date === undefined) {
      toastManager.warning($t('family_date_invalid'));
      return;
    }
    void manager.apply([{ type: Op.PartnershipUpdate, partnershipId: edge.id, version: edge.version, [field]: date }]);
  };
  const saveStatus = (status: string) => {
    const edge = couplePartnership;
    if (edge) {
      void manager.apply([
        {
          type: Op.PartnershipUpdate,
          partnershipId: edge.id,
          version: edge.version,
          status: status as FamilyPartnershipStatus,
        },
      ]);
    }
  };

  const found = $derived(
    [...graph.members.values()]
      .filter((member) => !member.isPlaceholder && member.name.toLowerCase().includes(query.trim().toLowerCase()))
      .slice(0, 7),
  );

  // ---------- tree ----------

  const backHref = $derived(spaceId ? Route.viewSpaceFamilyTrees({ spaceId }) : Route.familyTrees());
  const treeHref = (id: string) =>
    spaceId ? Route.viewSpaceFamilyTree({ spaceId, id }) : Route.viewFamilyTree({ id });
  const audience = $derived.by(() => {
    const [first, ...rest] = manager.tree.spaces;
    if (first) {
      return rest.length > 0
        ? $t('family_shared_in_spaces', { values: { name: first.name, count: rest.length } })
        : first.name;
    }
    if (manager.tree.users && manager.tree.users.length > 0) {
      return $t('family_shared_with_people', { values: { count: manager.tree.users.length } });
    }
    return manager.isOwner ? $t('family_only_you') : $t('family_shared_with_you');
  });

  const toggleSwitcher = async () => {
    popover = undefined;
    isSwitching = !isSwitching;
    if (isSwitching) {
      try {
        trees = await getFamilyTrees({ spaceId });
      } catch (error) {
        handleError(error, $t('family_unable_to_load'));
      }
    }
  };
  const createTree = async () => {
    close();
    const created = await modalManager.show(FamilyTreeModal, {
      space: spaceId === undefined ? undefined : { id: spaceId, name: spaceName },
    });
    if (created) {
      await goto(treeHref(created.id));
    }
  };
  const rename = async () => {
    const updated = await modalManager.show(FamilyTreeModal, { tree: manager.tree });
    if (updated) {
      manager.tree = updated;
    }
  };
  const shareTree = async () => {
    const updated = await modalManager.show(FamilyShareModal, { tree: manager.tree });
    if (updated) {
      manager.tree = updated;
    }
  };
  const removeTree = async () => {
    const isConfirmed = await modalManager.showDialog({
      title: $t('family_delete_tree'),
      prompt: $t('family_delete_tree_confirmation', {
        values: { name: manager.tree.name, count: manager.peopleCount },
      }),
      confirmText: $t('delete'),
    });
    if (!isConfirmed) {
      return;
    }
    try {
      await deleteFamilyTree({ id: manager.tree.id });
      await goto(backHref);
    } catch (error) {
      handleError(error, $t('family_unable_to_save'));
    }
  };
  const leave = async () => {
    try {
      await unshareFamilyTreeWithUser({ id: manager.tree.id, userId: authManager.user.id });
      await goto(Route.familyTrees());
    } catch (error) {
      handleError(error, $t('family_unable_to_save'));
    }
  };
  const menu = $derived([
    ...(manager.isOwner
      ? [
          { title: $t('rename'), icon: mdiPencilOutline, onAction: () => void rename() },
          {
            title: $t('family_delete_tree'),
            icon: mdiDeleteOutline,
            color: 'danger' as const,
            onAction: () => void removeTree(),
          },
        ]
      : []),
    ...(manager.tree.sharedWithYou ? [{ title: $t('leave'), icon: mdiExitToApp, onAction: () => void leave() }] : []),
  ]);

  const onfocus = () => {
    if (!manager.isBusy && !drag) {
      void manager.reload();
    }
  };
  const onkeydown = (event: KeyboardEvent) => {
    const isTyping = !!(event.target as HTMLElement).closest?.('input, textarea, select, [contenteditable]');
    if (event.key === 'Escape' && !event.defaultPrevented && !drag) {
      if (popover || isSwitching) {
        close();
      } else {
        manager.select(undefined);
      }
    }
    if (!isTyping && (event.metaKey || event.ctrlKey) && !event.shiftKey && event.key.toLowerCase() === 'z') {
      event.preventDefault();
      if (manager.canUndo) {
        void undo();
      }
    }
  };
  beforeNavigate(() => close());
  $effect(() => {
    if (manager.isLost) {
      void goto(backHref, { replaceState: true, invalidateAll: true });
    }
  });
</script>

<svelte:window {onkeydown} {onfocus} />

<UserPageLayout title=" " scrollbar={false}>
  {#snippet leading()}
    <IconButton
      icon={mdiArrowLeft}
      aria-label={$t('family_all_trees')}
      shape="round"
      variant="ghost"
      color="secondary"
      href={backHref}
    />
    <button
      type="button"
      class="flex min-w-0 items-center gap-1 rounded-xl px-2 py-1.5 hover:bg-subtle"
      aria-expanded={isSwitching}
      data-testid="family-switcher"
      onclick={() => void toggleSwitcher()}
    >
      <span class="truncate">{manager.tree.name}</span>
      <Icon
        icon={mdiChevronDown}
        size="1.1rem"
        class="shrink-0 text-gray-500 transition-transform {isSwitching ? 'rotate-180' : ''}"
        aria-hidden
      />
    </button>
    <span class="flex shrink-0 items-center gap-1.5 text-sm text-gray-500 max-md:hidden dark:text-gray-400">
      <Icon
        icon={manager.tree.spaces.length > 0 || !manager.isOwner || manager.tree.users?.length
          ? mdiAccountGroupOutline
          : mdiLockOutline}
        size="1rem"
        aria-hidden
      />
      {audience}
    </span>
  {/snippet}

  {#snippet buttons()}
    <div class="flex items-center gap-1">
      {#if manager.canEdit}
        <IconButton
          icon={mdiUndo}
          aria-label={$t('undo')}
          shape="round"
          variant="ghost"
          color="secondary"
          disabled={!manager.canUndo || manager.isBusy}
          onclick={() => void undo()}
        />
      {/if}
      <IconButton
        icon={mdiMagnify}
        aria-label={$t('family_find_someone')}
        shape="round"
        variant="ghost"
        color="secondary"
        onclick={() => {
          query = '';
          open({ type: 'find', ...corner() });
        }}
      />
      {#if manager.isOwner}
        <span class="max-md:hidden">
          <Button
            leadingIcon={mdiShareVariantOutline}
            size="small"
            variant="ghost"
            color="secondary"
            onclick={() => void shareTree()}
          >
            {$t('share')}
          </Button>
        </span>
      {/if}
      {#if manager.canEdit}
        <Button
          leadingIcon={mdiAccountPlus}
          size="small"
          shape="round"
          onclick={() => open({ type: 'add-loose', ...corner() })}
        >
          <span class="max-sm:hidden">{$t('family_add_person')}</span>
        </Button>
      {/if}
      {#if menu.length > 0}
        <ContextMenuButton
          aria-label={$t('more')}
          icon={mdiDotsVertical}
          shape="round"
          variant="ghost"
          color="secondary"
          items={menu}
        />
      {/if}
    </div>
  {/snippet}

  <div class="absolute inset-0 flex" data-testid="family-tree-page" hidden={manager.isLost}>
    {#if manager.canEdit && isListOpen}
      <div class="flex {manager.selectedId === undefined ? '' : 'max-xl:hidden'}">
        <FamilyPeopleList
          treeId={manager.tree.id}
          {spaceId}
          revision={manager.tree.revision}
          bind:drag
          onPick={(person) => chooseIfKnown(person, { x: 84, y: 60 }, (asNew) => void placeLoose(asNew))}
          onPickUnnamed={() => open({ type: 'add-loose', isNameOnly: true, x: 24, y: 24 })}
          onClose={() => (isListOpen = false)}
        />
      </div>
    {/if}

    <div class="relative flex min-w-0 flex-1" bind:clientWidth={boardWidth} bind:clientHeight={boardHeight}>
      <FamilyBoard
        bind:this={board}
        {manager}
        bind:drag
        {onRelate}
        {onPlace}
        onAdd={(kind, at) =>
          manager.selectedId !== undefined && open({ type: 'add', kind, targetId: manager.selectedId, ...inView(at) })}
        onChildLine={(childId, at) => open({ type: 'child', childId, ...inView(at) })}
        onCoupleLine={(couple, at) => open({ type: 'couple', couple, ...inView(at) })}
        onBackground={close}
      >
        {#snippet empty({ isOver })}
          <div
            class="pointer-events-none absolute inset-0 flex items-center justify-center"
            in:fade={{ duration: 200 }}
            data-testid="family-empty"
          >
            <svg
              class="absolute max-w-full"
              width="640"
              height="560"
              viewBox="-320 -280 640 560"
              fill="none"
              stroke-width="2"
              stroke-dasharray="3 7"
              stroke-linecap="round"
              aria-hidden="true"
              style="stroke:color-mix(in srgb, var(--immich-ui-muted) {isOver ? 60 : 30}%, transparent)"
            >
              <path
                d="M-75 -205 H75 M0 -205 V-60 M0 60 V150 Q0 166 -16 166 H-74 Q-90 166 -90 182 V190 M0 150 Q0 166 16 166 H74 Q90 166 90 182 V190"
              />
              <circle cx="-115" cy="-205" r="38" /><circle cx="115" cy="-205" r="38" />
              <circle cx="-90" cy="232" r="38" /><circle cx="90" cy="232" r="38" />
            </svg>
            <div
              data-family-overlay
              class="pointer-events-auto relative flex w-120 max-w-full flex-col items-center bg-light px-6 py-5 text-center"
            >
              {#if manager.canEdit}
                <h2 class="text-2xl font-semibold tracking-tight">
                  {isOver ? $t('family_drop_to_start') : $t('family_empty_title')}
                </h2>
                <p class="mt-1.5 mb-5 text-sm text-gray-500 dark:text-gray-400">{$t('family_empty_description')}</p>
                <div class="flex flex-wrap justify-center gap-2">
                  <Button shape="round" class="whitespace-nowrap" onclick={() => void startWithMe()}>
                    {$t('family_start_with_me')}
                  </Button>
                  <Button
                    shape="round"
                    variant="outline"
                    color="secondary"
                    class="whitespace-nowrap"
                    onclick={() =>
                      open({
                        type: 'add-loose',
                        isNameOnly: true,
                        x: Math.max(12, boardWidth / 2 - POPOVER_WIDTH / 2),
                        y: Math.max(12, boardHeight / 2 - 60),
                      })}
                  >
                    {$t('family_someone_without_photos')}
                  </Button>
                </div>
              {:else}
                <h2 class="text-2xl font-semibold tracking-tight">{$t('family_empty_viewer')}</h2>
              {/if}
            </div>
          </div>
        {/snippet}

        {#snippet overlay()}
          {#if manager.canEdit && (!isListOpen || manager.selectedId !== undefined)}
            <div data-family-overlay class="absolute inset-s-4 top-4 max-md:hidden {isListOpen ? 'xl:hidden' : ''}">
              <Button
                leadingIcon={mdiAccountMultiple}
                size="small"
                shape="round"
                variant="outline"
                color="secondary"
                onclick={() => {
                  isListOpen = true;
                  manager.select(undefined);
                }}
              >
                {$t('people')}
              </Button>
            </div>
          {/if}

          {#if popover}
            {#key popover}
              <div
                data-family-overlay
                in:fade={{ duration: 120 }}
                class="absolute z-30 max-h-[calc(100%-1.5rem)] w-80 max-w-[calc(100%-1.5rem)] cursor-default immich-scrollbar overflow-y-auto rounded-2xl border border-gray-200 bg-light p-4 text-dark shadow-lg dark:border-gray-700 dark:bg-gray-900"
                style="left:{shownAt.x}px;top:{shownAt.y}px"
                {@attach focusInput}
                role="dialog"
                tabindex="-1"
                aria-label={manager.tree.name}
                data-testid="family-popover"
              >
                {#if popover.type === 'add'}
                  {const { kind, targetId } = $derived(popover)}
                  <FamilyAddBox
                    treeId={manager.tree.id}
                    {spaceId}
                    title={$t(`family_add_${kind}_for`, { values: { name: short(targetId) } })}
                    onAdd={(person) => addRelative(person, targetId, kind)}
                  />
                {:else if popover.type === 'add-loose'}
                  {const { isNameOnly, side } = $derived(popover)}
                  <FamilyAddBox
                    treeId={manager.tree.id}
                    {spaceId}
                    title={$t('family_add_a_person')}
                    {isNameOnly}
                    onAdd={(person) => void placeLoose(person, side)}
                  />
                {:else if popover.type === 'name'}
                  {const { targetId, kind } = $derived(popover)}
                  <FamilyAddBox
                    treeId={manager.tree.id}
                    title={$t(`family_add_${kind}_for`, { values: { name: short(targetId) } })}
                    isNameOnly
                    onAdd={(person) => addRelative(person, targetId, kind)}
                  />
                {:else if popover.type === 'choose'}
                  {const { person, onChoose } = $derived(popover)}
                  <FamilyCopyChoice
                    name={person.name}
                    matches={person.matches}
                    fallback={newPersonOf(person)}
                    {onChoose}
                  />
                {:else if popover.type === 'child'}
                  {const { childId } = $derived(popover)}
                  <h3 class="mb-2 text-base font-medium">
                    {$t('family_parents_of', { values: { name: short(childId) } })}
                  </h3>
                  {#each parentsOf(graph, childId) as edge (edge.parentId)}
                    {const parent = $derived(graph.members.get(edge.parentId)!)}
                    <div class="flex items-center gap-3 py-1">
                      <FamilyPortrait
                        name={parent.name}
                        url={getMemberPictureUrl(manager.tree.id, parent)}
                        isPlaceholder={parent.isPlaceholder}
                        class="size-9 text-xs"
                      />
                      <span class="min-w-0 flex-1 truncate text-sm font-medium">{nameOf(edge.parentId)}</span>
                      <IconButton
                        icon={mdiLinkVariantOff}
                        size="small"
                        shape="round"
                        variant="ghost"
                        color="secondary"
                        aria-label={$t('family_remove_link_to', { values: { name: nameOf(edge.parentId) } })}
                        onclick={() =>
                          void apply(
                            [
                              {
                                type: Op.ParentRemove,
                                memberId: childId,
                                otherMemberId: edge.parentId,
                                version: edge.version,
                              },
                            ],
                            $t('family_parent_removed', {
                              values: { parent: short(edge.parentId), child: short(childId) },
                            }),
                          )}
                      />
                    </div>
                  {/each}
                  <p class="mt-2 text-sm text-gray-500 dark:text-gray-400">
                    {$t('family_move_hint', { values: { name: short(childId) } })}
                  </p>
                  {#if parentsOf(graph, childId).length > 1}
                    <Button
                      size="small"
                      shape="round"
                      variant="ghost"
                      color="danger"
                      class="-ms-2 mt-2"
                      leadingIcon={mdiLinkVariantOff}
                      onclick={() =>
                        void apply(
                          // Extra parents first, so none is promoted in between.
                          [...parentsOf(graph, childId)]
                            .sort((a, b) => Number(a.isMain) - Number(b.isMain))
                            .map((edge) => ({
                              type: Op.ParentRemove,
                              memberId: childId,
                              otherMemberId: edge.parentId,
                              version: edge.version,
                            })),
                          $t('family_parents_removed', { values: { child: short(childId) } }),
                        )}
                    >
                      {$t('family_remove_all')}
                    </Button>
                  {/if}
                {:else if popover.type === 'couple'}
                  {const edge = $derived(couplePartnership)}
                  {#if edge}
                    <h3 class="mb-3 text-base font-medium">
                      {$t('family_two_people', {
                        values: { one: short(edge.memberAId), two: short(edge.memberBId) },
                      })}
                    </h3>
                    <div class="grid grid-cols-2 gap-3">
                      <Field label={$t('family_from')}>
                        <Input
                          size="small"
                          value={edge.startDate ?? ''}
                          placeholder={$t('family_date_placeholder')}
                          onchange={(event: Event) => saveCouple('startDate', event)}
                        />
                      </Field>
                      <Field label={$t('family_until')}>
                        <Input
                          size="small"
                          value={edge.endDate ?? ''}
                          placeholder={$t('family_still_together')}
                          onchange={(event: Event) => saveCouple('endDate', event)}
                        />
                      </Field>
                    </div>
                    <label class="mt-3 flex items-center justify-between gap-3 text-sm">
                      {$t('family_status')}
                      <select
                        class="rounded-lg border border-gray-200 bg-light px-2 py-1 text-sm dark:border-gray-700"
                        value={edge.status}
                        onchange={(event) => saveStatus(event.currentTarget.value)}
                      >
                        {#each Object.values(FamilyPartnershipStatus) as status (status)}
                          <option value={status}>{$t(`family_status_${status}`)}</option>
                        {/each}
                      </select>
                    </label>
                    <div class="-ms-2 mt-3 flex flex-col items-start">
                      {#if edge.endDate}
                        <Button
                          size="small"
                          shape="round"
                          variant="ghost"
                          leadingIcon={mdiPlus}
                          onclick={() =>
                            void apply([
                              {
                                type: Op.PartnershipAdd,
                                partnershipId: newId(),
                                memberId: edge.memberAId,
                                otherMemberId: edge.memberBId,
                              },
                            ])}
                        >
                          {$t('family_together_again')}
                        </Button>
                      {/if}
                      <Button
                        size="small"
                        shape="round"
                        variant="ghost"
                        color="danger"
                        leadingIcon={mdiLinkVariantOff}
                        onclick={() =>
                          void apply(
                            [{ type: Op.PartnershipRemove, partnershipId: edge.id, version: edge.version }],
                            $t('family_partnership_removed', {
                              values: { one: short(edge.memberAId), two: short(edge.memberBId) },
                            }),
                          )}
                      >
                        {$t('family_remove_partnership')}
                      </Button>
                    </div>
                  {/if}
                {:else if popover.type === 'remove'}
                  {const { id } = $derived(popover)}
                  <h3 class="mb-1 text-base font-medium">
                    {$t('family_remove_title', { values: { name: nameOf(id) } })}
                  </h3>
                  <p class="mb-3 text-sm text-gray-500 dark:text-gray-400">
                    {$t('family_remove_splits', { values: { name: short(id) } })}
                  </p>
                  <div class="flex flex-col gap-2">
                    <Button size="small" shape="round" onclick={() => void remove(id, true)}>
                      {$t('family_keep_place')}
                    </Button>
                    <Button
                      size="small"
                      shape="round"
                      variant="ghost"
                      color="danger"
                      onclick={() => void remove(id, false)}
                    >
                      {$t('family_separate_branches')}
                    </Button>
                  </div>
                {:else if popover.type === 'find'}
                  <Input
                    placeholder={$t('family_find_in_tree')}
                    bind:value={query}
                    size="small"
                    leadingIcon={mdiMagnify}
                  />
                  <div class="mt-2">
                    {#each found as member (member.id)}
                      {const years = $derived(lifespan(member))}
                      <button
                        type="button"
                        class="flex w-full items-center gap-3 rounded-xl p-2 text-start hover:bg-subtle"
                        onclick={() => go(member.id)}
                      >
                        <FamilyPortrait
                          name={member.name}
                          url={getMemberPictureUrl(manager.tree.id, member)}
                          class="size-9 text-xs"
                        />
                        <span>
                          <span class="block text-sm font-medium">{nameOf(member.id)}</span>
                          <span class="block text-xs text-gray-500 dark:text-gray-400">
                            {$t(years.key as Translations, { values: years.values })}
                          </span>
                        </span>
                      </button>
                    {:else}
                      <p class="p-2 text-sm text-gray-500 dark:text-gray-400">{$t('family_no_one_by_name')}</p>
                    {/each}
                  </div>
                {:else if popover.type === 'photo'}
                  {const { id } = $derived(popover)}
                  <h3 class="mb-3 text-base font-medium">
                    {isPickingMe
                      ? $t('family_which_one_are_you')
                      : $t('family_link_person_title', { values: { name: nameOf(id) } })}
                  </h3>
                  <Input
                    placeholder={$t('search_people')}
                    bind:value={query}
                    size="small"
                    leadingIcon={mdiMagnify}
                    oninput={() => void searchPhotoPeople(query)}
                  />
                  <div class="mt-2">
                    {#each shownPhotoPeople as person (person.profile.type + person.profile.id)}
                      <button
                        type="button"
                        class="flex w-full items-center gap-3 rounded-xl p-2 text-start text-sm font-medium hover:bg-subtle"
                        onclick={() => void pickPhoto(person, id)}
                      >
                        <FamilyPortrait
                          name={person.name}
                          url={getProfileThumbnailUrl(person.profile)}
                          class="size-9 text-xs"
                        />
                        <span class="truncate">{person.name || $t('family_unnamed')}</span>
                      </button>
                    {:else}
                      <p class="p-2 text-sm text-gray-500 dark:text-gray-400">{$t('family_no_one_by_name')}</p>
                    {/each}
                  </div>
                {:else if popover.step.type === 'second-parent'}
                  {const { memberId, childIds } = $derived(popover.step)}
                  <h3 class="mb-3 text-base font-medium">
                    {$t('family_also_parent_of', {
                      values: { name: short(memberId), children: childIds.map((id) => short(id)).join(', ') },
                    })}
                  </h3>
                  <div class="flex gap-2">
                    <Button
                      size="small"
                      shape="round"
                      fullWidth
                      onclick={() =>
                        void apply(
                          childIds.map((childId) => ({
                            type: Op.ParentAdd,
                            memberId: childId,
                            otherMemberId: memberId,
                          })),
                        )}
                    >
                      {$t('yes')}
                    </Button>
                    <Button size="small" shape="round" fullWidth variant="outline" color="secondary" onclick={close}>
                      {$t('no')}
                    </Button>
                  </div>
                {:else if popover.step.type === 'other-parent'}
                  {const { childId, memberId, options } = $derived(popover.step)}
                  {const current = $derived(mainParentsOf(graph, childId))}
                  <h3 class="mb-2 text-base font-medium">
                    {$t('family_other_parent_of', { values: { name: short(childId) } })}
                  </h3>
                  {#each [...options, undefined] as option (option ?? 'unknown')}
                    {const isChosen = $derived(option === undefined ? current.length === 1 : current.includes(option))}
                    <button
                      type="button"
                      class="flex w-full items-center gap-3 rounded-xl p-2 text-start text-sm font-medium hover:bg-subtle"
                      onclick={() =>
                        isChosen
                          ? close()
                          : void apply([
                              {
                                type: Op.MainParentsSet,
                                memberId: childId,
                                parentIds: option === undefined ? [memberId] : [memberId, option],
                                expectedParentIds: current,
                              },
                            ])}
                    >
                      <FamilyPortrait
                        name={option === undefined ? '' : nameOf(option)}
                        url={option === undefined
                          ? undefined
                          : getMemberPictureUrl(manager.tree.id, graph.members.get(option)!)}
                        isPlaceholder={option === undefined}
                        class="size-9 text-xs"
                      />
                      <span class="truncate">{option === undefined ? $t('family_unknown') : nameOf(option)}</span>
                      {#if isChosen}<Icon icon={mdiCheck} size="1.1rem" class="ms-auto text-primary" aria-hidden />{/if}
                    </button>
                  {/each}
                {:else}
                  {const { childId, parentId } = $derived(popover.step)}
                  <h3 class="mb-1 text-base font-medium">
                    {$t('family_kind_title', { values: { parent: short(parentId), child: short(childId) } })}
                  </h3>
                  <p class="mb-3 text-sm text-gray-500 dark:text-gray-400">
                    {$t('family_kind_description', { values: { child: short(childId) } })}
                  </p>
                  <div class="flex flex-wrap gap-2">
                    {#each ['birth', 'adoptive', 'foster', 'step', 'guardian'] as const as kind (kind)}
                      <Button
                        size="tiny"
                        shape="round"
                        variant="outline"
                        color="secondary"
                        onclick={() =>
                          void apply([
                            {
                              type: Op.ParentUpdate,
                              memberId: childId,
                              otherMemberId: parentId,
                              version: parentsOf(graph, childId).find((edge) => edge.parentId === parentId)?.version,
                              kind: kind as FamilyParentKind,
                            },
                          ])}
                      >
                        {$t(`family_parent_${kind}`)}
                      </Button>
                    {/each}
                    <Button size="tiny" shape="round" variant="ghost" color="secondary" onclick={close}>
                      {$t('family_just_parent')}
                    </Button>
                  </div>
                {/if}
              </div>
            {/key}
          {/if}

          {#if isSwitching}
            <div
              data-family-overlay
              class="absolute inset-s-3 top-2 z-30 w-72 max-w-[calc(100%-1.5rem)] rounded-2xl border border-gray-200 bg-light p-2 text-dark shadow-lg dark:border-gray-700 dark:bg-gray-900"
              in:fly={{ y: -6, duration: 140 }}
              data-testid="family-switcher-list"
            >
              {#each trees as item (item.id)}
                <a
                  href={treeHref(item.id)}
                  class="flex items-center gap-3 rounded-xl p-2 hover:bg-subtle"
                  aria-current={item.id === manager.tree.id ? 'page' : undefined}
                  onclick={close}
                >
                  <Icon
                    icon={mdiFamilyTree}
                    size="1.25rem"
                    class={item.id === manager.tree.id ? 'text-primary' : 'text-gray-500'}
                    aria-hidden
                  />
                  <span class="min-w-0 flex-1">
                    <span class="block truncate text-sm font-medium">{item.name}</span>
                    <span class="block text-xs text-gray-500 dark:text-gray-400">
                      {$t('family_people_count', { values: { count: item.peopleCount } })}
                    </span>
                  </span>
                  {#if item.id === manager.tree.id}
                    <Icon icon={mdiCheck} size="1.1rem" class="text-primary" aria-hidden />
                  {/if}
                </a>
              {/each}
              <button
                type="button"
                class="mt-1 flex w-full items-center gap-3 rounded-xl p-2 text-start text-sm font-medium text-primary hover:bg-subtle"
                onclick={() => void createTree()}
              >
                <Icon icon={mdiPlus} size="1.25rem" aria-hidden />{$t('family_new_tree')}
              </button>
            </div>
          {/if}
        {/snippet}
      </FamilyBoard>
    </div>

    {#if manager.selected}
      <FamilyDetails
        {manager}
        onGo={go}
        onApply={apply}
        {onRemove}
        onPartnership={(edge) =>
          open({
            type: 'couple',
            couple: {
              key: edge.id,
              a: edge.memberAId,
              b: edge.memberBId,
              partnershipIds: [edge.id],
              ended: false,
              label: '',
            },
            ...inView({ x: boardWidth - POPOVER_WIDTH, y: 80 }),
          })}
        onLinkPhoto={(id) => void openPhoto(id)}
        onSetMe={(id) => void onSetMe(id)}
        onPortrait={(id, file) => void manager.setPortrait(id, file)}
        onRemovePortrait={(id) => void manager.removePortrait(id)}
        onClose={() => manager.select(undefined)}
      />
    {/if}
  </div>
</UserPageLayout>
