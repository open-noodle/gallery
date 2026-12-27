// Private mode for workflows (specs/2026-12-27-private-mode-design.md, "Who may see or act on a private photo",
// case 2). A workflow run is processing of the photo that triggered it, so it may act on that photo even when it is
// private: it is the owner's photo going through the owner's pipeline. For anything else the run touches (an album
// list, another photo named by a plugin) it gets the strict form, so its reach does not grow when a plugin or a new
// host function asks for more. The run's AuthDto carries the photo's id in `workflowAssetIds`; the only reader is
// `privateViewer` (src/gallery/utils/asset-private.ts).
import { WorkflowType } from 'src/enum.js';

/** What a workflow run's token and AuthDto carry for private mode. */
export type WorkflowPrivateClaim = { workflowAssetIds?: string[] };

/** The photo a run may act on despite private mode: an asset workflow's trigger photo; nothing for other types. */
export const workflowPrivateScope = (type: WorkflowType, entityId?: string): WorkflowPrivateClaim =>
  type === WorkflowType.AssetV1 && entityId ? { workflowAssetIds: [entityId] } : {};

/** The claim read back from a run's token (signed by the server); anything malformed counts as none. */
export const workflowPrivateClaim = (token: WorkflowPrivateClaim): WorkflowPrivateClaim =>
  Array.isArray(token.workflowAssetIds) && token.workflowAssetIds.every((id) => typeof id === 'string')
    ? { workflowAssetIds: token.workflowAssetIds }
    : {};
