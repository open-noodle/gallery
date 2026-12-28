import { kotlinList, run, swiftList } from '#lib/gallery/edit/stickers-fixture.ts';
import android from '../../../../../gallery-android/core/rest/src/main/kotlin/de/opennoodle/gallery/core/rest/editor/EmojiList.kt?raw';
import fixture from '../../../../../gallery-android/fixtures/stickers/stickers.json';
import ios from '../../../../../gallery-ios/Sources/CoreModel/Editor/EmojiList.swift?raw';

// After a change: `node src/lib/gallery/edit/export-stickers.ts` from web/.
describe('the stickers of the native apps', () => {
  it.each(fixture.cases)('$id', ({ steps }) => {
    for (const { fn, input, expected } of steps) {
      expect(run(fn, input), JSON.stringify({ fn, input })).toEqual(expected);
    }
  });

  it('are the ones of the web', () => {
    // The ranges come from the Unicode of whatever wrote them, so only the emoji are compared.
    const emoji = (list: string) => list.split('\n').filter((line) => line.includes('|'));
    expect(emoji(ios)).toEqual(emoji(swiftList()));
    expect(emoji(android)).toEqual(emoji(kotlinList()));
  });
});
