import type { TimelineManager } from '#lib/managers/timeline-manager/timeline-manager.svelte.ts';
import { HeldTimeBuckets } from './held-time-buckets';

const june = { timeBucket: '2024-06-01', count: 3 };

const timeline = () => ({ isInitialized: true, timelineBuckets: [june] }) as unknown as TimelineManager;

const reload = (manager: TimelineManager) => {
  manager.isInitialized = false;
  manager.timelineBuckets = [];
};

describe('HeldTimeBuckets', () => {
  it('holds the last loaded buckets while the timeline reloads', () => {
    const held = new HeldTimeBuckets();
    const manager = timeline();
    held.read(manager, 'a');

    reload(manager);

    expect(held.read(manager, 'a')).toEqual([june]);
  });

  it('reads an empty result once it has loaded', () => {
    const held = new HeldTimeBuckets();
    const manager = timeline();
    held.read(manager, 'a');

    manager.timelineBuckets = [];

    expect(held.read(manager, 'a')).toEqual([]);
  });

  it.each([
    ['another timeline', () => timeline(), 'a'],
    ['another scope', (manager: TimelineManager) => manager, 'b'],
  ])('does not hand the buckets to %s', (_, next, scope) => {
    const held = new HeldTimeBuckets();
    const manager = timeline();
    held.read(manager, 'a');
    const other = next(manager);

    reload(other);

    expect(held.read(other, scope)).toEqual([]);
  });

  it('forgets on clear', () => {
    const held = new HeldTimeBuckets();
    const manager = timeline();
    held.read(manager, 'a');
    reload(manager);

    held.clear();

    expect(held.read(manager, 'a')).toEqual([]);
  });

  it('reads nothing without a timeline', () => {
    expect(new HeldTimeBuckets().read(undefined, 'a')).toEqual([]);
  });
});
