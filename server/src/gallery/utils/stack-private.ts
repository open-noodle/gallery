// Private mode in stack writes that are not one SQL query (specs/2026-12-27-private-mode-design.md, "A photo the
// caller cannot see is a photo that is not there").
import type { AuthDto } from 'src/dtos/auth.dto.js';
import { privateAssetHidden } from 'src/gallery/utils/access-private.js';
import { privateViewer } from 'src/gallery/utils/asset-private.js';
import type { AccessRepository } from 'src/repositories/access.repository.js';
import type { StackRepository } from 'src/repositories/stack.repository.js';

/**
The stack that holds `assetId`, as `getForAssetRemoval` reads it but as the caller sees it: none when the photo is
hidden from them (a photo they cannot see is not in the stack), and with the primary they see in place of a stored one
that is hidden from them (the stand-in, src/gallery/utils/stack-stand-in.ts), so removing that one is refused as
removing the primary is, or the different answers would tell the caller that the stack holds a photo they cannot see.
Asks nothing more when the stored primary is visible to them.
*/
export const stackForAssetRemoval = async (
  accessRepository: AccessRepository,
  stackRepository: StackRepository,
  auth: AuthDto,
  assetId: string,
) => {
  if (await privateAssetHidden(accessRepository, auth, assetId)) {
    return;
  }
  const stack = await stackRepository.getForAssetRemoval(assetId);
  if (
    !stack?.id ||
    !stack.primaryAssetId ||
    !(await privateAssetHidden(accessRepository, auth, stack.primaryAssetId))
  ) {
    return stack;
  }
  const shown = await stackRepository.getById(stack.id, auth.user.id, privateViewer(auth));
  return { ...stack, primaryAssetId: shown?.primaryAssetId ?? null };
};
