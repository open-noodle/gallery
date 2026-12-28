import { AuthDto } from 'src/dtos/auth.dto.js';
import { AccessRepository } from 'src/repositories/access.repository.js';

/**
The assets among `assetIds` that the caller owns (specs/2026-12-11-tag-non-owner-owner-metadata-design.md).

`TagService` updates the owner's tag metadata (`asset_exif.tags`, locked, then written to the XMP sidecar) only for
these. The caller always owns the tag they change, and since #1344 only the asset owner's tags reach the asset's
metadata, so a tag change on an asset someone else owns can never change that metadata; skipping it keeps that
user's action out of the owner's sidecar.

`hasElevatedPermission` is true on purpose: this is a pure ownership check, not an access grant, so the owner's
Locked and trashed assets count as theirs and a rename by the owner still updates all of them.
*/
export const ownAssetIds = (access: AccessRepository, auth: AuthDto, assetIds: Iterable<string>) =>
  access.asset.checkOwnerAccess(auth.user.id, new Set(assetIds), true);
