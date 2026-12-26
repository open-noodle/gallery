import { run } from '#lib/gallery/create/collage-fixture.ts';
import fixture from '../../../../../gallery-android/fixtures/collage/collage.json';

// The native apps replay the same file, so a change here without a new export would draw another collage on a phone.
describe('the collage fixture shared with the native apps', () => {
  it.each(fixture.cases)('$id', ({ steps }) => {
    for (const { fn, input, expected } of steps) {
      expect(run(fn, input), JSON.stringify({ fn, input })).toEqual(expected);
    }
  });
});
