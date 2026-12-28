import { Command, CommandRunner, Option } from 'nest-commander';
import { PrivateModeReleaseTarget } from 'src/gallery/dtos/private-mode.dto.js';
import { PrivateModeService } from 'src/gallery/services/private-mode.service.js';

type Options = { toLocked?: boolean; makeOrdinary?: boolean };

/**
`immich-admin private-photos`: lists who has private photos, or releases them all, for a downgrade to a Gallery release
without private mode (the migration's down() refuses while any photo is private) or before switching back to Immich
by hand. specs/2026-12-27-private-mode-design.md, "Switching back" (its "Downgrading." paragraph).
*/
@Command({
  name: 'private-photos',
  description: 'Show who has private photos, or move them all to the Locked Folder or make them ordinary photos',
})
export class PrivatePhotosCommand extends CommandRunner {
  constructor(private service: PrivateModeService) {
    super();
  }

  async run(_parameters: string[], { toLocked, makeOrdinary }: Options = {}): Promise<void> {
    try {
      if (toLocked && makeOrdinary) {
        process.exitCode = 1;
        console.error('Choose one: --to-locked or --make-ordinary.');
        return;
      }

      const owners = await this.service.getOwnersWithPrivatePhotos();
      const total = owners.reduce((sum, { count }) => sum + count, 0);
      if (total === 0) {
        console.log('No photos are private.');
        return;
      }

      if (!toLocked && !makeOrdinary) {
        console.log(`${total} photos are private, of ${owners.length} users:`);
        for (const { ownerId, count } of owners) {
          console.log(`  ${ownerId}: ${count}`);
        }
        console.log(
          '\nTo release them all, run this command again with --to-locked (each owner finds them in their Locked Folder, ' +
            'out of every album) or --make-ordinary (everyone they are shared with sees them again).',
        );
        return;
      }

      const target = toLocked ? PrivateModeReleaseTarget.Locked : PrivateModeReleaseTarget.Ordinary;
      const { released } = await this.service.releasePrivatePhotos(undefined, target);
      console.log(
        toLocked
          ? `${released} private photos moved to their owners' Locked Folders.`
          : `${released} photos are no longer private.`,
      );
    } catch (error) {
      process.exitCode = 1;
      console.error(error);
      console.error('\nSome photos may already have been released. Run the command again to see what is left.');
    }
  }

  @Option({ flags: '--to-locked', description: "Move every private photo to its owner's Locked Folder" })
  parseToLocked() {
    return true;
  }

  @Option({ flags: '--make-ordinary', description: 'Mark every private photo as not private' })
  parseMakeOrdinary() {
    return true;
  }
}
