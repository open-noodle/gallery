import { assetViewerManager, type Faces } from '#lib/managers/asset-viewer-manager.svelte.ts';
import type { AssetResponseDto } from '@immich/sdk';

type AssetPerson = NonNullable<AssetResponseDto['people']>[number];

/**
What "Add a name" in the info panel was clicked on (specs/2026-12-26-name-faces-from-info-panel-design.md): a face
nobody is assigned to, or a person without a name, with their face in this asset when it has one.
*/
export type NamingTarget =
  | { kind: 'face'; assetId: string; face: Faces }
  | { kind: 'person'; assetId: string; person: AssetPerson; face?: Faces };

const idOf = (target: NamingTarget) => (target.kind === 'face' ? target.face.id : target.person.id);

/**
The picker opens in the place of the Edit people panel and shares its open state, so everything that closes that panel
(leaving the asset, closing the viewer) closes this one too.
*/
class FaceNaming {
  target = $state<NamingTarget>();
  /** The asset whose ungrouped faces are all listed. Kept here because the info panel unmounts while a face is named. */
  expandedAssetId = $state<string>();
  /** Which "Add a name" button takes the focus when the info panel is back: the one clicked, or the first one left. */
  #focus: string | 'first' | undefined;

  open(target: NamingTarget) {
    this.target = target;
    assetViewerManager.openEditFacesPanel();
  }

  close(outcome: 'cancelled' | 'saved') {
    if (this.target) {
      this.#focus = outcome === 'saved' ? 'first' : idOf(this.target);
    }
    this.target = undefined;
    assetViewerManager.closeEditFacesPanel();
  }

  /** Forgets the target without moving the focus, for when the panel goes away by itself. */
  clear() {
    this.target = undefined;
  }

  /** Attachment for an "Add a name" button. */
  takeFocus = (id: string) => (element: HTMLElement) => {
    if (this.#focus === 'first' || this.#focus === id) {
      this.#focus = undefined;
      element.focus();
      // Focusing a button lights up its face in the photo, which nobody asked for here.
      assetViewerManager.clearHighlightedFaces();
    }
  };
}

export const faceNaming = new FaceNaming();
