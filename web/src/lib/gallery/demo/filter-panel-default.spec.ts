import { loadFilterCollapsed, saveFilterCollapsed } from '#lib/components/filter-panel/filter-panel.ts';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { afterEach, beforeEach, describe, expect, it } from 'vitest';

describe('filter panel default', () => {
  beforeEach(() => localStorage.clear());
  afterEach(() => {
    authManager.isDemo = false;
    localStorage.clear();
  });

  it('starts closed in the demo', () => {
    authManager.isDemo = true;
    expect(loadFilterCollapsed()).toBe(true);
  });

  it('stays open in the demo once a visitor opened it', () => {
    authManager.isDemo = true;
    saveFilterCollapsed(false);
    expect(loadFilterCollapsed()).toBe(false);
  });

  it('still starts open outside the demo', () => {
    expect(loadFilterCollapsed()).toBe(false);
  });
});
