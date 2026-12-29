// The filter panel loads its lists (people, places, cameras, tags, and the cities and models under them) itself, so a
// lock or an unlock reaches them only by mounting the panel again (specs/2026-12-27-private-mode-design.md, "Web",
// "Lock, unlock, expiry"). This finds every place that mounts one and checks it sits inside
// `{#key privateMode.viewVersion}`.
const sources = import.meta.glob<string>(
  ['/src/**/*.svelte', '!/src/**/__tests__/**', '!/src/**/*.test-wrapper.svelte'],
  {
    query: '?raw',
    import: 'default',
    eager: true,
  },
);

const unkeyedPanels = (source: string) => {
  let text = source;
  for (let previous = ''; previous !== text;) {
    previous = text;
    text = text.replaceAll(/<!--[\s\S]*?-->/g, '');
  }
  const keys: string[] = [];
  let unkeyed = 0;
  for (const [token, key] of text.matchAll(/\{#key\s+([^}]*)|\{\/key\}|<FilterPanel\b/g)) {
    if (token.startsWith('{#key')) {
      keys.push(key);
    } else if (token === '{/key}') {
      keys.pop();
    } else if (keys.every((expression) => !expression.includes('privateMode.viewVersion'))) {
      unkeyed++;
    }
  }
  return unkeyed;
};

describe('filter panels after a lock', () => {
  it('mounts every filter panel inside a key on the lock', () => {
    const mounting = Object.entries(sources).filter(([, source]) => /<FilterPanel\b/.test(source));
    expect(mounting.length).toBeGreaterThan(0);
    expect(mounting.filter(([, source]) => unkeyedPanels(source) > 0).map(([path]) => path)).toEqual([]);
  });
});
