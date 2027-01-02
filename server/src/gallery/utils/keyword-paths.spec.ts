import { describe, expect, it } from 'vitest';
import { mergeKeywordPaths } from './keyword-paths.js';

describe('ChromaForge keyword paths', () => {
  it('uses the assigned path rather than its flat compatibility copies', () => {
    expect(mergeKeywordPaths(['Group/Label'], ['Group', 'Label', 'OtherLabel'], 'Chromaforge')).toEqual([
      'Group/Label',
      'OtherLabel',
    ]);
  });

  it('preserves an explicitly assigned flat path even when it equals a hierarchy level', () => {
    expect(mergeKeywordPaths(['Group/Label', 'Label'], ['Group', 'Label'], 'Chromaforge')).toEqual([
      'Group/Label',
      'Label',
    ]);
  });

  it('preserves flat-only and other writers’ metadata', () => {
    expect(mergeKeywordPaths([], ['Group', 'Label'], 'Chromaforge')).toEqual(['Group', 'Label']);
    expect(mergeKeywordPaths(['Group/Label'], ['Group', 'Label'], 'Other')).toEqual(['Group/Label', 'Group', 'Label']);
    expect(mergeKeywordPaths(['Group/Label'], ['Label'], undefined)).toEqual(['Group/Label', 'Label']);
  });

  it('keeps unrelated and escaped slash keywords and deduplicates exact paths', () => {
    expect(mergeKeywordPaths(['Group/A|B'], ['Group', 'A/B', 'OtherLabel', 'OtherLabel'], 'Chromaforge')).toEqual([
      'Group/A|B',
      'OtherLabel',
    ]);
  });
});
