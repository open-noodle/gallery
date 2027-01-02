import { Command, CommandRunner, InquirerService, Option, Question, QuestionSet } from 'nest-commander';
import { GalleryDataCounts } from 'src/gallery/repositories/switch-to-immich.repository.js';
import { SwitchRefusedError, SwitchToImmichService } from 'src/gallery/services/switch-to-immich.service.js';

const GUIDE = 'https://docs.opennoodle.de/guides/switch-back-to-immich';
const CONFIRMATION = 'leave gallery';

type Options = {
  dryRun?: boolean;
  yes?: boolean;
  discardSpaces?: boolean;
  keepFavorites?: boolean;
  privateAsOrdinary?: boolean;
};

const describePrivatePhotos = (count: number, asOrdinary: boolean) =>
  asOrdinary
    ? `
Immich has no private mode: ${count} private photos stay as ordinary photos, and everyone they are shared with sees
them again.
`
    : `
Immich has no private mode: ${count} private photos go to their owners' Locked Folders, out of every
album, unless you choose to leave them as ordinary photos that everyone they are shared with sees again.
`;

const describeCounts = (counts: GalleryDataCounts, privateAsOrdinary: boolean) => `
This removes what only Gallery has:
  shared spaces: ${counts.spaces}
  user groups: ${counts.userGroups}
  pets: ${counts.pets}
  video trims: ${counts.videoTrims} (the full videos come back)
  photo adjustments: ${counts.imageAdjustments} (the original colours come back)
  and Gallery's own settings, such as classification categories.
Full list: ${GUIDE}
${counts.privatePhotos > 0 ? describePrivatePhotos(counts.privatePhotos, privateAsOrdinary) : ''}
Your ${counts.assets} photos and videos stay.
`;

@Command({
  name: 'switch-to-immich',
  description: 'Remove everything Gallery added to the database, so that Immich can use it',
})
export class SwitchToImmichCommand extends CommandRunner {
  constructor(
    private service: SwitchToImmichService,
    private inquirer: InquirerService,
  ) {
    super();
  }

  async run(_parameters: string[], options: Options = {}): Promise<void> {
    try {
      await this.switch(options);
    } catch (error) {
      process.exitCode = 1;
      if (error instanceof SwitchRefusedError) {
        console.error(`\nCannot switch yet. Nothing was changed.\n${error.message}\n`);
        return;
      }
      console.error(error);
      console.error(
        '\nThe switch did not finish. Your database is still a Gallery database, unless the lines above say',
      );
      console.error('that Gallery data was removed.\n');
    }
  }

  private async switch({ dryRun, yes, discardSpaces, keepFavorites = false, privateAsOrdinary = false }: Options) {
    const counts = await this.service.check();
    console.log('Checks passed: Gallery is stopped, and all files are on disk.');
    console.log(describeCounts(counts, privateAsOrdinary));
    if (dryRun) {
      console.log('Dry run: nothing was changed.');
      return;
    }

    let keepSpaces = counts.spaces > 0 && !discardSpaces;
    if (!yes) {
      if (keepSpaces) {
        const answer = await this.inquirer.ask<{ keepSpaces: boolean }>('prompt-keep-spaces', {});
        keepSpaces = answer.keepSpaces;
      }
      if (counts.privatePhotos > 0 && !privateAsOrdinary) {
        const answer = await this.inquirer.ask<{ toLocked: boolean }>('prompt-private-to-locked', {});
        privateAsOrdinary = !answer.toLocked;
      }
      const { confirmation } = await this.inquirer.ask<{ confirmation: string }>('prompt-leave-gallery', {});
      if (confirmation.trim().toLowerCase() !== CONFIRMATION) {
        console.log('Nothing was changed.');
        return;
      }
    }

    console.log('Backing up the database...');
    console.log(`Backup saved: ${await this.service.backup()}`);
    await this.service.removeGalleryData({ keepSpaces, keepFavorites, privateAsOrdinary });
    console.log(`Gallery data removed. The database is ready for Immich ${this.service.immichVersion} or newer.`);
    await this.service.clearJobs();
    console.log('Job queues cleared.');
    console.log(`
Now change the two image names in docker-compose.yml:
  ghcr.io/immich-app/immich-server
  ghcr.io/immich-app/immich-machine-learning
and set this in .env:
  IMMICH_VERSION=v${this.service.immichVersion}
Then run: docker compose up -d

Do not start Gallery again before that: it would add its tables back.
`);
  }

  @Option({ flags: '--dry-run', description: 'Check and show what would be removed, then stop' })
  parseDryRun() {
    return true;
  }

  @Option({
    flags: '--yes',
    description: 'Do not ask anything: keep spaces as albums, move private photos to the Locked Folder and go ahead',
  })
  parseYes() {
    return true;
  }

  @Option({ flags: '--discard-spaces', description: 'Delete shared spaces instead of keeping them as shared albums' })
  parseDiscardSpaces() {
    return true;
  }

  @Option({
    flags: '--private-as-ordinary',
    description: 'Leave private photos as ordinary photos instead of moving them to the Locked Folder',
  })
  parsePrivateAsOrdinary() {
    return true;
  }

  @Option({
    flags: '--keep-favorites',
    description: "Keep favorites on other people's photos, as a private album the photo owners cannot see",
  })
  parseKeepFavorites() {
    return true;
  }
}

@QuestionSet({ name: 'prompt-keep-spaces' })
export class PromptKeepSpacesQuestion {
  @Question({ message: 'Keep the shared spaces as shared albums? [Y/n]', name: 'keepSpaces' })
  parse(value = ''): boolean {
    return ['', 'y', 'yes'].includes(value.trim().toLowerCase());
  }
}

@QuestionSet({ name: 'prompt-private-to-locked' })
export class PromptPrivateToLockedQuestion {
  @Question({ message: 'Move the private photos to the Locked Folder? [Y/n]', name: 'toLocked' })
  parse(value = ''): boolean {
    return ['', 'y', 'yes'].includes(value.trim().toLowerCase());
  }
}

@QuestionSet({ name: 'prompt-leave-gallery' })
export class PromptLeaveGalleryQuestion {
  @Question({ message: `Type "${CONFIRMATION}" to continue:`, name: 'confirmation' })
  parse(value = ''): string {
    return value;
  }
}

export const switchToImmichProviders = [
  SwitchToImmichCommand,
  PromptKeepSpacesQuestion,
  PromptPrivateToLockedQuestion,
  PromptLeaveGalleryQuestion,
];
