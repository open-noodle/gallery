import { kotlinLenses, run, swiftLenses } from '#lib/gallery/edit/lenses-fixture.ts';
import android from '../../../../../gallery-android/core/rest/src/main/kotlin/de/opennoodle/gallery/core/rest/editor/LensList.kt?raw';
import fixture from '../../../../../gallery-android/fixtures/lenses/lenses.json';
import ios from '../../../../../gallery-ios/Sources/CoreModel/Editor/LensList.swift?raw';

const datasets: Record<string, unknown> = fixture.datasets;
const filled = (input: object) =>
  Object.fromEntries(
    Object.entries(input).map(([key, value]) => {
      const name = (value as { dataset?: string } | null)?.dataset;
      return [key, name ? datasets[name] : value];
    }),
  );

// After a change: `node src/lib/gallery/edit/export-lenses.ts` from web/.
describe('the lenses of the native apps', () => {
  it.each(fixture.cases)('$id', ({ steps }) => {
    for (const { fn, input, expected } of steps) {
      expect(run(fn, filled(input)), fn).toEqual(expected);
    }
  });

  it('are the ones of the web', () => {
    expect(ios).toBe(swiftLenses());
    expect(android).toBe(kotlinLenses());
  });
});
