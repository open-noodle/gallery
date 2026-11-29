import type { FamilyTreeRepository } from 'src/gallery/repositories/family-tree.repository.js';

/**
Hands a user's family trees to somebody who could already edit them, before the account and its spaces are deleted.
A tree nobody else could edit goes with the account (specs/2026-11-29-family-trees-design.md). Spaces the new owner is
not in lose the tree without an activity entry: an entry would name the new owner to people who do not know them.
*/
export const handOverFamilyTrees = async (
  { familyTreeRepository }: { familyTreeRepository: FamilyTreeRepository },
  userId: string,
) => {
  await familyTreeRepository.transaction(async (trx) => {
    for (const { id: treeId } of await familyTreeRepository.getOwned(userId, trx)) {
      const successor = await familyTreeRepository.getSuccessor(treeId, userId, trx);
      await (successor
        ? familyTreeRepository.handOver(treeId, successor, trx)
        : familyTreeRepository.delete(treeId, trx));
    }
  });
};
