import { SharedSpaceActivityType } from 'src/gallery/enum.js';
import type { FamilyTreeRepository } from 'src/gallery/repositories/family-tree.repository.js';
import type { SharedSpaceRepository } from 'src/repositories/shared-space.repository.js';

/**
Hands a user's family trees to somebody who could already edit them, before the account and its spaces are deleted.
A tree nobody else could edit goes with the account (specs/2026-11-29-family-trees-design.md).
*/
export const handOverFamilyTrees = async (
  repositories: { familyTreeRepository: FamilyTreeRepository; sharedSpaceRepository: SharedSpaceRepository },
  userId: string,
) => {
  const { familyTreeRepository, sharedSpaceRepository } = repositories;
  const unlinked = await familyTreeRepository.transaction(async (trx) => {
    const rows: { treeId: string; spaceId: string; userId: string }[] = [];
    for (const { id: treeId } of await familyTreeRepository.getOwned(userId, trx)) {
      const successor = await familyTreeRepository.getSuccessor(treeId, userId, trx);
      if (!successor) {
        await familyTreeRepository.delete(treeId, trx);
        continue;
      }
      const spaceIds = await familyTreeRepository.handOver(treeId, successor, trx);
      rows.push(...spaceIds.map((spaceId) => ({ treeId, spaceId, userId: successor })));
    }
    return rows;
  });
  for (const { spaceId, treeId, userId: actorId } of unlinked ?? []) {
    await sharedSpaceRepository.logActivity({
      spaceId,
      userId: actorId,
      type: SharedSpaceActivityType.FamilyTreeUnlink,
      data: { treeId },
    });
  }
};
