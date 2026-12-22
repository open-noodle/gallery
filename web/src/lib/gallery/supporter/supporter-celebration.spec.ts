import { burst, confetti, rocket, step } from '#lib/gallery/supporter/supporter-celebration.ts';
import { describe, expect, it } from 'vitest';

// A fixed sequence, so a run is the same every time.
const seeded = (seed: number) => {
  let s = seed >>> 0;
  return () => {
    s = (s + 0x6d_2b_79_f5) >>> 0;
    let t = Math.imul(s ^ (s >>> 15), s | 1);
    t ^= t + Math.imul(t ^ (t >>> 7), t | 61);
    return ((t ^ (t >>> 14)) >>> 0) / 4_294_967_296;
  };
};

describe('supporter celebration', () => {
  it('a rocket rises to its apex and bursts there into a flash and sparks', () => {
    const rng = seeded(1);
    let particles = [rocket(200, 800, 300, 200, 1)];
    for (let i = 0; i < 200 && particles.some((p) => p.kind === 'rocket'); i++) {
      particles = step(particles, 1 / 60, rng);
    }
    const flash = particles.find((p) => p.kind === 'flash')!;
    expect(flash).toBeDefined();
    expect(Math.abs(flash.y - 300)).toBeLessThan(25);
    expect(particles.filter((p) => p.kind === 'spark').length).toBeGreaterThan(80);
  });

  it('confetti is thrown up, then falls under gravity, and everything is gone within four seconds', () => {
    const rng = seeded(2);
    let particles = confetti(400, 500, 60, rng);
    expect(particles.every((p) => p.vy < 0)).toBe(true);
    for (let i = 0; i < 30; i++) {
      particles = step(particles, 1 / 60, rng);
    }
    const lowest = Math.max(...particles.map((p) => p.y));
    for (let i = 0; i < 60; i++) {
      particles = step(particles, 1 / 60, rng);
    }
    expect(Math.max(...particles.map((p) => p.y))).toBeGreaterThan(lowest);
    for (let i = 0; i < 240; i++) {
      particles = step(particles, 1 / 60, rng);
    }
    expect(particles).toHaveLength(0);
  });

  it('a burst uses only the Gallery petal colours and white', () => {
    const colours = new Set(burst(0, 0, 1, seeded(3)).map((p) => p.color));
    for (const colour of colours) {
      expect(['#4E82F3', '#6FC154', '#ECB32A', '#D72D26', '#B17DFF', '#ffffff']).toContain(colour);
    }
  });
});
