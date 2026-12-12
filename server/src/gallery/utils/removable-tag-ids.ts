import { AuthDto } from 'src/dtos/auth.dto.js';
import { TagResponseDto } from 'src/dtos/tag.dto.js';
import { AccessRepository } from 'src/repositories/access.repository.js';

/**
`removableTagIds` for a single-asset read (specs/2026-12-12-tag-remove-own-on-others-photo-design.md): the ids of the
tags on the asset that the caller owns. A tag's owner may unlink it from any asset (`TagService.removeAssets`), and
nobody else may, so the web shows the remove control exactly where removal works, for the asset's owner too. The
response says nothing about who owns any other tag. Keeps the order of the asset's tags; no query without tags.
*/
export const resolveRemovableTagIds = async (
  access: AccessRepository,
  auth: AuthDto,
  tags: Pick<TagResponseDto, 'id'>[] | undefined,
): Promise<string[]> => {
  const tagIds = (tags ?? []).map(({ id }) => id);
  if (tagIds.length === 0) {
    return [];
  }

  const own = await access.tag.checkOwnerAccess(auth.user.id, new Set(tagIds));
  return tagIds.filter((id) => own.has(id));
};
