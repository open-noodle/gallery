import { run } from '#lib/gallery/creations/creations-fixture.ts';
import fixture from '../../../../../gallery-android/fixtures/creations/creations.json';

// The native apps replay the same file, so a change here without a new export would save another picture on a phone.
describe('the creations fixture shared with the native apps', () => {
  it.each(fixture.cases)('$id', ({ steps }) => {
    for (const { fn, input, expected } of steps) {
      expect(run(fn, input), JSON.stringify({ fn, input })).toEqual(expected);
    }
  });
});
