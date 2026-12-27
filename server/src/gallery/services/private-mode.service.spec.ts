import { UNDO_WINDOW_SECONDS, effectiveUnlockMinutes } from 'src/gallery/services/private-mode.service.js';

// The endpoint gates are covered by test/medium/specs/gallery/private-mode-role-matrix.medium.spec.ts; this is the
// arithmetic of how long an unlock lasts (specs/2026-12-27-private-mode-design.md, "Unlock").
describe('effectiveUnlockMinutes', () => {
  it.each([
    // [the user's choice, the admin cap, the result]; null is "until locked" for the choice, "no cap" for the cap
    [5, null, 5],
    [60, null, 60],
    [null, null, null],
    [5, 15, 5],
    [60, 15, 15],
    [null, 15, 15],
    [15, 15, 15],
    [null, 5, 5],
  ])('choice %s with cap %s lasts %s', (choice, cap, expected) => {
    expect(effectiveUnlockMinutes(choice, cap)).toBe(expected);
  });

  it('gives Undo two minutes', () => {
    expect(UNDO_WINDOW_SECONDS).toBe(120);
  });
});
