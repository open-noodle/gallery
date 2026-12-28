import { STILL, compose, invert, moveBetween, partOf, zoomFrames, type Move } from './zoom-geometry';

const near = { left: 100, top: 300, width: 200, height: 100 };
const deep = { left: 0, top: 50, width: 600, height: 300 };
const view = { width: 600, height: 800 };

const expectMove = (actual: Move, expected: Move) => {
  expect(actual.scale).toBeCloseTo(expected.scale);
  expect(actual.x).toBeCloseTo(expected.x);
  expect(actual.y).toBeCloseTo(expected.y);
};
const moveOf = ({ transform }: Keyframe): Move => {
  const { a, e, f } = new DOMMatrixReadOnly(transform as string);
  return { scale: a, x: e, y: f };
};
const place = ({ scale, x, y }: Move, { left, top }: { left: number; top: number }) => ({
  left: left * scale + x,
  top: top * scale + y,
});

describe('zoom geometry', () => {
  it('brings the card to where the nearer view shows it', () => {
    const move = moveBetween(near, deep);

    expect(move.scale).toBeCloseTo(3);
    expect(place(move, near)).toEqual({ left: expect.closeTo(0), top: expect.closeTo(50) });
  });

  it('is undone by its inverse', () => {
    const move = moveBetween(near, deep);

    expectMove(compose(move, invert(move)), STILL);
  });

  it('starts still and ends at the whole move', () => {
    const move = moveBetween(near, deep);

    expectMove(partOf(move, 0), STILL);
    expectMove(partOf(move, 1), move);
  });

  it.each([true, false])('keeps the card in both views on top of itself (inwards: %s)', (inwards) => {
    const { farther, nearer } = zoomFrames({ near, deep, view, inwards });

    for (const [index, frame] of farther.entries()) {
      const card = place(moveOf(frame), near);
      const opened = place(moveOf(nearer[index]), deep);
      expect(opened.left).toBeCloseTo(card.left, 1);
      expect(opened.top).toBeCloseTo(card.top, 1);
    }
  });

  it.each([true, false])('ends with the new view in place and in full (inwards: %s)', (inwards) => {
    const { farther, nearer } = zoomFrames({ near, deep, view, inwards });

    expectMove(moveOf((inwards ? nearer : farther).at(-1)!), STILL);
    expect(nearer.at(-1)!.opacity).toBe(inwards ? 1 : 0);
  });

  it('starts from where the old view has drifted to', () => {
    const drift = { scale: 1.04, x: -10, y: -20 };
    const { farther } = zoomFrames({ near, deep, view, inwards: true, drift });

    expectMove(moveOf(farther[0]), drift);
  });

  it.each([true, false])('hides the farther view while the nearer one covers it (inwards: %s)', (inwards) => {
    const { farther } = zoomFrames({ near, deep, view, inwards });

    expect(farther.at(inwards ? -1 : 0)!.opacity).toBe(0);
    expect(farther.at(inwards ? 0 : -1)!.opacity).toBe(1);
  });
});
