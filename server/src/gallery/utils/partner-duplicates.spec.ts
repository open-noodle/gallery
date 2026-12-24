import type { AuthDto } from 'src/dtos/auth.dto.js';
import type { SystemConfig } from 'src/dtos/config.dto.js';
import { findPartnerDuplicates } from 'src/gallery/utils/partner-duplicates.js';

const checksum = Buffer.from('a'.repeat(40), 'hex');
const auth = { user: { id: 'user-id' } } as AuthDto;

const setup = (skipPartnerDuplicates: boolean) => {
  const getByChecksums = vitest.fn().mockResolvedValue([
    { id: 'first', checksum },
    { id: 'second', checksum },
  ]);
  const getConfig = vitest.fn().mockResolvedValue({ server: { skipPartnerDuplicates } } as SystemConfig);
  return { getByChecksums, deps: { repository: { getByChecksums } as never, getConfig } };
};

describe(findPartnerDuplicates.name, () => {
  it('asks nothing while the setting is off', async () => {
    const { deps, getByChecksums } = setup(false);
    await expect(findPartnerDuplicates(deps, auth, [checksum])).resolves.toEqual({});
    expect(getByChecksums).not.toHaveBeenCalled();
  });

  it('asks nothing for a shared-link upload', async () => {
    const { deps, getByChecksums } = setup(true);
    const sharedLink = { user: auth.user, sharedLink: {} } as AuthDto;
    await expect(findPartnerDuplicates(deps, sharedLink, [checksum])).resolves.toEqual({});
    expect(getByChecksums).not.toHaveBeenCalled();
  });

  it('keys the first partner asset of each file by hex checksum', async () => {
    const { deps, getByChecksums } = setup(true);
    await expect(findPartnerDuplicates(deps, auth, [checksum])).resolves.toEqual({
      [checksum.toString('hex')]: { id: 'first', isTrashed: false },
    });
    expect(getByChecksums).toHaveBeenCalledWith('user-id', [checksum]);
  });
});
