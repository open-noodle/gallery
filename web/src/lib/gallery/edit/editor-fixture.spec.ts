import { run } from '#lib/gallery/edit/editor-fixture.ts';
import fixture from '../../../../../gallery-android/fixtures/editor/editor.json';

// The native apps replay the same file, so a change here without a new export would edit a photo differently on a phone.
describe('the editor fixture shared with the native apps', () => {
  it.each(fixture.cases)('$id', ({ steps }) => {
    for (const { fn, input, expected } of steps) {
      expect(run(fn, input), JSON.stringify({ fn, input })).toEqual(expected);
    }
  });
});
