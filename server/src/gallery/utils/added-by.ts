import { expressionBuilder, sql, type Expression, type SqlBool } from 'kysely';
import { mapUser, type UserResponseDto } from 'src/dtos/user.dto.js';
import type { LibraryLoginRepository } from 'src/gallery/repositories/library-login.repository.js';
import type { DB } from 'src/schema/index.js';
import { asUuid } from 'src/utils/database.js';

/** Assets of `ownerId`'s library that `userId` added; none without an owner. Needs `asset` in scope. */
export const addedByCondition = (userId: string, ownerId: string | undefined): Expression<SqlBool> => {
  if (!ownerId) {
    return sql<SqlBool>`false`;
  }
  const eb = expressionBuilder<DB, 'asset'>();
  return eb.and([
    eb('asset.ownerId', '=', asUuid(ownerId)),
    eb.exists(
      eb
        .selectFrom('asset_added_by')
        .select('asset_added_by.assetId')
        .whereRef('asset_added_by.assetId', '=', 'asset.id')
        .where('asset_added_by.userId', '=', asUuid(userId)),
    ),
  ]);
};

/** Who added an asset of `ownerId`'s library, for the people who work in it; undefined when only its owner does. */
export const resolveAddedByUser = async (
  repository: Pick<LibraryLoginRepository, 'getPeople' | 'getAddedBy'>,
  ownerId: string,
  assetId: string,
): Promise<UserResponseDto | undefined> => {
  const people = await repository.getPeople(ownerId);
  const user = people.length > 0 ? await repository.getAddedBy(assetId) : undefined;
  return user && mapUser(user);
};
