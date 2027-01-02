import { InquirerService } from 'nest-commander';
import { Mock } from 'vitest';
import {
  PromptKeepSpacesQuestion,
  PromptPrivateToLockedQuestion,
  SwitchToImmichCommand,
} from 'src/gallery/commands/switch-to-immich.command.js';
import { SwitchRefusedError, SwitchToImmichService } from 'src/gallery/services/switch-to-immich.service.js';

const counts = {
  assets: 20,
  spaces: 2,
  userGroups: 0,
  pets: 1,
  videoTrims: 0,
  imageAdjustments: 0,
  privatePhotos: 0,
};

describe(SwitchToImmichCommand.name, () => {
  const calls: string[] = [];
  const service = {
    immichVersion: '4.0.1',
    check: vitest.fn(),
    backup: vitest.fn(),
    removeGalleryData: vitest.fn(),
    clearJobs: vitest.fn(),
  };
  let ask: Mock;

  // Resolves like the real call, and records that it ran.
  const record = (call: string, result?: string) => () => {
    calls.push(call);
    return Promise.resolve(result);
  };
  let run: (options?: object) => Promise<void>;

  const answer = (answers: { keepSpaces?: boolean; confirmation?: string }) =>
    ask.mockImplementation(() => Promise.resolve(answers));

  beforeEach(() => {
    calls.length = 0;
    ask = vitest.fn();
    service.check.mockReset().mockResolvedValue(counts);
    service.backup.mockReset().mockImplementation(record('backup', '/data/backups/x'));
    service.removeGalleryData.mockReset().mockImplementation(record('remove'));
    service.clearJobs.mockReset().mockImplementation(record('jobs'));
    vitest.spyOn(console, 'log').mockReturnValue();
    vitest.spyOn(console, 'error').mockReturnValue();
    const command = new SwitchToImmichCommand(
      service as unknown as SwitchToImmichService,
      { ask } as unknown as InquirerService,
    );
    run = (options = {}) => command.run([], options);
  });

  afterEach(() => {
    process.exitCode = undefined;
    vitest.restoreAllMocks();
  });

  it('changes nothing on a dry run', async () => {
    await run({ dryRun: true });
    expect(calls).toEqual([]);
    expect(ask).not.toHaveBeenCalled();
  });

  it('changes nothing without the typed confirmation', async () => {
    answer({ keepSpaces: true, confirmation: 'yes' });
    await run();
    expect(calls).toEqual([]);
  });

  it('backs up before it removes anything', async () => {
    answer({ keepSpaces: true, confirmation: 'Leave Gallery ' });
    await run();
    expect(calls).toEqual(['backup', 'remove', 'jobs']);
    expect(service.removeGalleryData).toHaveBeenCalledWith({
      keepSpaces: true,
      keepFavorites: false,
      privateAsOrdinary: false,
    });
  });

  it('removes nothing when the backup fails', async () => {
    service.backup.mockRejectedValue(new Error('disk full'));
    await run({ yes: true });
    expect(calls).toEqual([]);
    expect(process.exitCode).toBe(1);
  });

  it('explains a refusal without a stack trace', async () => {
    service.check.mockRejectedValue(new SwitchRefusedError('stop Gallery first'));
    await run({ yes: true });
    expect(calls).toEqual([]);
    expect(process.exitCode).toBe(1);
    expect(console.error).toHaveBeenCalledExactlyOnceWith(expect.stringContaining('stop Gallery first'));
  });

  it.each([
    [{ yes: true }, 2, { keepSpaces: true, keepFavorites: false, privateAsOrdinary: false }],
    [{ yes: true, discardSpaces: true }, 2, { keepSpaces: false, keepFavorites: false, privateAsOrdinary: false }],
    [{ yes: true, keepFavorites: true }, 2, { keepSpaces: true, keepFavorites: true, privateAsOrdinary: false }],
    [{ yes: true }, 0, { keepSpaces: false, keepFavorites: false, privateAsOrdinary: false }],
    [{ yes: true, privateAsOrdinary: true }, 0, { keepSpaces: false, keepFavorites: false, privateAsOrdinary: true }],
  ])('passes %o with %i spaces on', async (options, spaces, expected) => {
    service.check.mockResolvedValue({ ...counts, spaces });
    await run(options);
    expect(service.removeGalleryData).toHaveBeenCalledWith(expected);
  });

  it.each([
    [true, false],
    [false, true],
  ])('asks about private photos: to the Locked Folder %s, ordinary %s', async (toLocked, privateAsOrdinary) => {
    service.check.mockResolvedValue({ ...counts, spaces: 0, privatePhotos: 3 });
    answer({ toLocked, confirmation: 'leave gallery' } as never);
    await run();
    expect(ask).toHaveBeenCalledWith('prompt-private-to-locked', {});
    expect(service.removeGalleryData).toHaveBeenCalledWith({
      keepSpaces: false,
      keepFavorites: false,
      privateAsOrdinary,
    });
  });

  it('does not ask about private photos when there are none, or when the flag chose', async () => {
    answer({ confirmation: 'leave gallery' });
    await run();
    service.check.mockResolvedValue({ ...counts, privatePhotos: 3 });
    await run({ privateAsOrdinary: true, discardSpaces: true });
    expect(ask).not.toHaveBeenCalledWith('prompt-private-to-locked', {});
  });

  it.each([
    [{ dryRun: true }, "go to their owners' Locked Folders"],
    [{ dryRun: true, privateAsOrdinary: true }, 'stay as ordinary photos'],
  ])('summarizes the private photos as %o will move them', async (options, text) => {
    service.check.mockResolvedValue({ ...counts, privatePhotos: 3 });
    await run(options);
    expect(console.log).toHaveBeenCalledWith(expect.stringContaining(text));
  });

  it('moves private photos to the Locked Folder when Enter is pressed', () => {
    const question = new PromptPrivateToLockedQuestion();
    expect([question.parse(''), question.parse('yes'), question.parse('n')]).toEqual([true, true, false]);
  });

  it('keeps spaces when Enter is pressed', () => {
    const question = new PromptKeepSpacesQuestion();
    expect([question.parse(''), question.parse(), question.parse('Y'), question.parse('n')]).toEqual([
      true,
      true,
      true,
      false,
    ]);
  });
});
