import { run } from '#lib/gallery/edit/markup-fixture.ts';
import fixture from '../../../../../gallery-android/fixtures/markup/markup.json';

const datasets = fixture.datasets as Record<string, unknown>;
const resolve = (input: object) =>
  Object.fromEntries(
    Object.entries(input).map(([key, value]) => [key, value?.dataset ? datasets[value.dataset as string] : value]),
  );

// The native apps replay the same file, so a change here without a new export would put a drawing elsewhere on a phone.
describe('the Markup fixture shared with the native apps', () => {
  it.each(fixture.cases)('$id', ({ steps }) => {
    for (const { fn, input, expected } of steps) {
      const got = run(fn, resolve(input));
      if (fn !== 'magnify') {
        expect(got, JSON.stringify({ fn, input })).toEqual(expected);
        continue;
      }
      // What the server draws; a shade can round the other way.
      const colors = expected as number[];
      expect((got as number[]).length).toBe(colors.length);
      expect(Math.max(...(got as number[]).map((value, i) => Math.abs(value - colors[i])))).toBeLessThanOrEqual(1);
    }
  });
});
