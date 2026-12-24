import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { SystemConfig } from 'src/dtos/config.dto.js';
import type { PartnerDuplicateRepository } from 'src/gallery/repositories/partner-duplicate.repository.js';

type Dependencies = {
  repository: PartnerDuplicateRepository;
  getConfig: () => Promise<SystemConfig>;
};

/**
`server.skipPartnerDuplicates`: the partners' assets an upload of these files is a duplicate of, by hex checksum.
Empty while the setting is off and for shared-link uploads. Only for checksums the uploader has nothing of their own
for: callers look their own up first, or overwrite these entries with them.
(specs/2026-12-23-skip-partner-duplicates-design.md)
*/
export async function findPartnerDuplicates(
  { repository, getConfig }: Dependencies,
  auth: AuthDto,
  checksums: Buffer[],
): Promise<Record<string, { id: string; isTrashed: boolean }>> {
  const duplicates: Record<string, { id: string; isTrashed: boolean }> = {};
  if (auth.sharedLink) {
    return duplicates;
  }

  const { server } = await getConfig();
  if (!server.skipPartnerDuplicates) {
    return duplicates;
  }

  for (const { id, checksum } of await repository.getByChecksums(auth.user.id, checksums)) {
    duplicates[checksum.toString('hex')] ??= { id, isTrashed: false };
  }
  return duplicates;
}
