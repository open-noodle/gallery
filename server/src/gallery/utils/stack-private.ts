// Private mode in stack writes that are not one SQL query (specs/2026-12-27-private-mode-design.md, "A photo the
// caller cannot see is a photo that is not there").
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { privateAssetHidden } from 'src/gallery/utils/album-private.js';
import { privateViewer } from 'src/gallery/utils/asset-private.js';
import type { AccessRepository } from 'src/repositories/access.repository.js';
import type { StackRepository } from 'src/repositories/stack.repository.js';

/**
Whether `assetId` is the stack's primary for the caller: the stored one, or the one they see in its place when the
stored one is hidden from them (the stand-in, src/gallery/utils/stack-stand-in.ts). Removing either is refused alike, or
the different answers would tell the caller that the stack holds a photo they cannot see. Asks nothing more when the
stored primary is visible to them.
*/
export const isStackPrimaryFor = async (
  repositories: { access: AccessRepository; stack: StackRepository },
  auth: AuthDto,
  stack: { id: string; primaryAssetId: string | null },
  assetId: string,
): Promise<boolean> => {
  if (stack.primaryAssetId === assetId) {
    return true;
  }
  if (!stack.primaryAssetId || !(await privateAssetHidden(repositories.access, auth, stack.primaryAssetId))) {
    return false;
  }
  const shown = await repositories.stack.getById(stack.id, auth.user.id, privateViewer(auth));
  return shown?.primaryAssetId === assetId;
};
