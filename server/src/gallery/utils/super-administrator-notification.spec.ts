import { describe, expect, it } from 'vitest';
import { Permission } from 'src/enum.js';
import { superAdministratorRules } from 'src/gallery/utils/super-administrator-access.js';
import { describeSuperAdministratorChange } from 'src/gallery/utils/super-administrator-notification.js';

describe('describeSuperAdministratorChange', () => {
  it('says what every recorded permission changed', () => {
    const written = Object.entries(superAdministratorRules)
      .filter(([, rule]) => rule.write)
      .map(([permission]) => permission);
    const described = Object.fromEntries(
      written.map((permission) => [permission, describeSuperAdministratorChange('Alice', permission, 1)]),
    );
    expect(described).toEqual({
      [Permission.AssetEditCreate]: 'Alice edited a photo of yours.',
      [Permission.AssetEditDelete]: 'Alice reverted the edits to a photo of yours.',
      [Permission.AssetShare]: 'Alice added a photo of yours to an album.',
      [Permission.AlbumUpdate]: 'Alice changed one of your albums.',
      [Permission.AlbumDelete]: 'Alice deleted one of your albums.',
      [Permission.AlbumShare]: 'Alice changed one of your albums.',
      [Permission.AlbumAssetCreate]: 'Alice changed one of your albums.',
      [Permission.AlbumAssetDelete]: 'Alice changed one of your albums.',
      [Permission.AlbumUserCreate]: 'Alice changed one of your albums.',
      [Permission.AlbumUserUpdate]: 'Alice changed one of your albums.',
      [Permission.AlbumUserDelete]: 'Alice changed one of your albums.',
    });
  });
});
