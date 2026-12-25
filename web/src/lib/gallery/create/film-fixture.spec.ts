import { run } from '#lib/gallery/create/film-fixture.ts';
import fixture from '../../../../../gallery-android/fixtures/film/film.json';

// The native apps replay the same file, so a change here without a new export would show another film on a phone.
describe('the film fixture shared with the native apps', () => {
  it.each(fixture.cases)('$id', ({ steps }) => {
    for (const { fn, input, expected } of steps) {
      expect(run(fn, input), JSON.stringify({ fn, input })).toEqual(expected);
    }
  });
});
