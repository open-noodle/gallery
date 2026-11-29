import { handleError } from '#lib/utils/handle-error.ts';
import {
  FamilyTreeRole,
  changeFamilyTree,
  deleteFamilyMemberPortrait,
  getFamilyTree,
  isHttpError,
  undoFamilyTreeChange,
  uploadFamilyMemberPortrait,
  type FamilyOperationDto,
  type FamilyTreeChangeResponseDto,
  type FamilyTreeResponseDto,
} from '@immich/sdk';
import { toastManager } from '@immich/ui';
import { t } from 'svelte-i18n';
import { get } from 'svelte/store';
import { componentsOf, mainParentsOf, toFamilyGraph, topOf } from './graph.ts';
import { layoutFamily } from './layout.ts';

const hiddenKey = (treeId: string) => `family-tree-hidden:${treeId}`;
const readHidden = (treeId: string): string[] => {
  try {
    const value: unknown = JSON.parse(localStorage.getItem(hiddenKey(treeId)) ?? '[]');
    return Array.isArray(value) ? value.filter((id) => typeof id === 'string') : [];
  } catch {
    return [];
  }
};

/** One open family tree: its data, what is drawn, and this session's undo. */
export class FamilyTreeManager {
  tree = $state.raw<FamilyTreeResponseDto>() as FamilyTreeResponseDto;
  selectedId = $state<string>();
  /** Whose lines this viewer chose to follow. Not stored. */
  follow = $state.raw<string[]>([]);
  isBusy = $state(false);
  /** The viewer may no longer open this tree. */
  isLost = $state(false);
  #changes = $state.raw<string[]>([]);
  // Read when the layout is next computed, which the change that adds the person causes.
  // eslint-disable-next-line svelte/prefer-svelte-reactivity
  #sides = new Map<string, number>();
  #sideCount = 0;

  graph = $derived(toFamilyGraph(this.tree));
  /** People whose own family this viewer hid. Kept in their browser, per tree. */
  hidden = $state.raw<string[]>([]);
  layout = $derived(layoutFamily(this.graph, { follow: this.follow, sides: this.#sides, hidden: this.hidden }));
  canEdit = $derived(this.tree.role !== FamilyTreeRole.Viewer);
  isOwner = $derived(this.tree.role === FamilyTreeRole.Owner);
  canUndo = $derived(this.#changes.length > 0);
  meId = $derived(this.tree.members.find((member) => member.isMe)?.id);
  peopleCount = $derived(this.tree.members.filter((member) => !member.isPlaceholder).length);
  selected = $derived(this.selectedId === undefined ? undefined : this.graph.members.get(this.selectedId));

  constructor(tree: FamilyTreeResponseDto) {
    this.tree = tree;
    this.hidden = readHidden(tree.id);
  }

  hideFamily(id: string) {
    this.#setHidden([...this.hidden.filter((other) => other !== id), id]);
  }

  showFamily(id: string) {
    this.#setHidden(this.hidden.filter((other) => other !== id));
  }

  #setHidden(ids: string[]) {
    this.hidden = ids;
    try {
      localStorage.setItem(hiddenKey(this.tree.id), JSON.stringify(ids));
    } catch {
      // Not remembered, as in a private window.
    }
  }

  /** Redraws a group from the line that contains this person. */
  followLine(id: string) {
    const group = componentsOf(this.graph).find((item) => item.has(id));
    this.follow = [id, ...this.follow.filter((other) => !group?.has(other))];
  }

  select(id: string | undefined) {
    this.selectedId = id;
    if (id === undefined || this.layout.positions.has(id)) {
      return;
    }
    // Someone in a hidden family was asked for, so it is shown again.
    if (this.hidden.length > 0) {
      this.#setHidden([]);
    }
    if (!this.layout.positions.has(id)) {
      this.followLine(id);
    }
  }

  /** Where a new unconnected person was dropped: left or right of the main tree. */
  rememberSide(id: string, side: -1 | 1) {
    this.#sideCount++;
    this.#sides.set(id, side * this.#sideCount);
  }

  async apply(operations: FamilyOperationDto[]): Promise<boolean> {
    return this.#run(() => changeFamilyTree({ id: this.tree.id, familyTreeChangesDto: { operations } }));
  }

  async setPortrait(memberId: string, file: Blob): Promise<boolean> {
    const version = this.graph.members.get(memberId)?.version ?? 0;
    return this.#run(() =>
      uploadFamilyMemberPortrait({
        id: this.tree.id,
        memberId,
        version,
        familyTreePortraitUploadDto: { file },
      }),
    );
  }

  async removePortrait(memberId: string): Promise<boolean> {
    const version = this.graph.members.get(memberId)?.version ?? 0;
    return this.#run(() => deleteFamilyMemberPortrait({ id: this.tree.id, memberId, version }));
  }

  async undo(): Promise<boolean> {
    const changeId = this.#changes.at(-1);
    if (!changeId || this.isBusy) {
      return false;
    }
    const isDone = await this.#run(
      () => undoFamilyTreeChange({ id: this.tree.id, changeId }),
      'family_undo_refused',
      // Refused for good. After a network error it can be tried again.
      () => this.#forget(changeId),
    );
    if (isDone) {
      this.#forget(changeId);
    }
    return isDone;
  }

  #forget(changeId: string) {
    this.#changes = this.#changes.filter((other) => other !== changeId);
  }

  async reload(): Promise<void> {
    try {
      this.#set(await getFamilyTree({ id: this.tree.id }));
    } catch (error) {
      if (isHttpError(error) && (error.status === 404 || error.status === 403)) {
        // Access ended while the page was open: nothing of the tree stays on it.
        this.isLost = true;
        return;
      }
      handleError(error, get(t)('family_unable_to_load'));
    }
  }

  async #run(
    call: () => Promise<FamilyTreeChangeResponseDto>,
    conflictKey = 'family_changed_by_other',
    onRefused?: () => void,
  ) {
    if (this.isBusy) {
      return false;
    }
    this.isBusy = true;
    try {
      const { tree, changeId } = await call();
      this.#set(tree);
      if (changeId) {
        this.#changes = [...this.#changes, changeId];
      }
      return true;
    } catch (error) {
      if (isHttpError(error) && error.status === 403) {
        // No longer an editor: the tree as a viewer sees it.
        await this.reload();
        handleError(error, get(t)('family_unable_to_save'));
      } else if (isHttpError(error) && (error.status === 409 || error.status === 404)) {
        onRefused?.();
        toastManager.warning(get(t)(conflictKey as never));
        await this.reload();
      } else {
        handleError(error, get(t)('family_unable_to_save'));
      }
      return false;
    } finally {
      this.isBusy = false;
    }
  }

  #set(tree: FamilyTreeResponseDto) {
    this.tree = tree;
    if (this.selectedId !== undefined && !this.graph.members.has(this.selectedId)) {
      this.selectedId = undefined;
    }
    this.follow = this.follow.filter((id) => this.graph.members.has(id));
  }

  /** The top of whoever is drawn first, for "Top of tree". */
  get topId() {
    const root = this.layout.roots[0];
    return root === undefined ? undefined : mainParentsOf(this.graph, root).length > 0 ? topOf(this.graph, root) : root;
  }
}
