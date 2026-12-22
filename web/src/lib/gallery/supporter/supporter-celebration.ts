// The thank-you celebration: rockets bursting into sparks (after Noodle Fit's celebration) and a confetti burst of
// petals (after Velorido's motion kit), in the Gallery petal colours. Presentation only. The particle step is pure, so
// a test replays it without a DOM; `celebrate` draws it on a canvas that exists only while particles live.

import { PETALS } from '#lib/gallery/supporter/supporter-art.ts';

export type Rng = () => number;

export const PETAL_COLOURS = [...PETALS.map(([colour]) => colour), '#ffffff'];

export interface Particle {
  kind: 'rocket' | 'spark' | 'flash' | 'petal' | 'dot' | 'star';
  x: number;
  y: number;
  vx: number;
  vy: number;
  /** Gravity, px/s². */
  g: number;
  /** Drag, per second. */
  drag: number;
  age: number;
  life: number;
  color: string;
  size: number;
  rot: number;
  vr: number;
  /** A spark that throws small white sparks late in its life. */
  crackle?: boolean;
  /** A rocket bursts here, at this scale. */
  burstScale?: number;
}

const rnd = (rng: Rng, a: number, b: number) => a + rng() * (b - a);
const pick = <T>(rng: Rng, list: readonly T[]): T => list[Math.floor(rng() * list.length)];
const base = { age: 0, rot: 0, vr: 0, drag: 0, g: 0 };

/** A rocket from (x, y) that reaches `apexY` under gravity and bursts there. */
export const rocket = (x: number, y: number, apexY: number, targetX: number, scale: number): Particle => {
  const g = 900;
  const vy = -Math.sqrt(2 * g * Math.max(10, y - apexY));
  const t = -vy / g;
  return {
    ...base,
    kind: 'rocket',
    x,
    y,
    vx: (targetX - x) / t,
    vy,
    g,
    life: t,
    color: '#fff6dc',
    size: 2.5,
    burstScale: scale,
  };
};

/** A firework burst: a flash and a ring of sparks, about a third of them filling the middle. */
export const burst = (x: number, y: number, scale: number, rng: Rng): Particle[] => {
  const out: Particle[] = [
    { ...base, kind: 'flash', x, y, vx: 0, vy: 0, life: 0.3, color: pick(rng, PETAL_COLOURS), size: 90 * scale },
  ];
  const n = Math.round(110 * scale);
  const top = 380 * scale;
  for (let i = 0; i < n; i++) {
    const a = rng() * Math.PI * 2;
    const s = top * (i % 3 === 0 ? Math.sqrt(rng()) * 0.8 : rnd(rng, 0.86, 1));
    out.push({
      ...base,
      kind: 'spark',
      x,
      y,
      vx: Math.cos(a) * s,
      vy: Math.sin(a) * s,
      g: 260,
      drag: 2.1,
      life: rnd(rng, 1.1, 1.8),
      color: pick(rng, PETAL_COLOURS),
      size: rnd(rng, 1.6, 2.8),
      crackle: rng() < 0.12,
    });
  }
  return out;
};

/** Confetti thrown upward from (x, y): petals, dots and stars that tumble down. */
export const confetti = (x: number, y: number, count: number, rng: Rng): Particle[] =>
  Array.from({ length: count }, () => {
    const a = -Math.PI / 2 + rnd(rng, -1.1, 1.1);
    const s = rnd(rng, 420, 980);
    return {
      ...base,
      kind: pick(rng, ['petal', 'petal', 'dot', 'star'] as const),
      x,
      y,
      vx: Math.cos(a) * s,
      vy: Math.sin(a) * s,
      g: 1300,
      drag: 1.6,
      life: rnd(rng, 2.2, 3.4),
      color: pick(rng, PETAL_COLOURS),
      size: rnd(rng, 8, 15),
      rot: rng() * Math.PI * 2,
      vr: rnd(rng, -9, 9),
    };
  });

/**
Moves every particle on by `dt` seconds and returns the ones still alive, plus what bursting rockets and crackling
sparks threw.
*/
export const step = (particles: Particle[], dt: number, rng: Rng): Particle[] => {
  const next: Particle[] = [];
  for (const p of particles) {
    p.age += dt;
    if (p.age >= p.life) {
      if (p.kind === 'rocket') {
        next.push(...burst(p.x, p.y, p.burstScale ?? 1, rng));
      }
      continue;
    }
    const keep = Math.exp(-p.drag * dt);
    p.vx *= keep;
    p.vy = p.vy * keep + p.g * dt;
    p.x += p.vx * dt;
    p.y += p.vy * dt;
    p.rot += p.vr * dt;
    if (p.crackle && p.age > p.life * 0.62) {
      p.crackle = false;
      for (let i = 0; i < 4; i++) {
        const a = rng() * Math.PI * 2;
        next.push({
          ...base,
          kind: 'spark',
          x: p.x,
          y: p.y,
          vx: Math.cos(a) * 90,
          vy: Math.sin(a) * 90,
          g: 120,
          drag: 3,
          life: 0.35,
          color: '#ffffff',
          size: 1.4,
        });
      }
    }
    next.push(p);
  }
  return next;
};

// Unit shapes (size 1), built once and scaled per particle.
const PETAL_PATH = (() => {
  const path = new Path2D();
  path.moveTo(0, -0.5);
  path.bezierCurveTo(0.5, -0.25, 1 / 3, 0.5, 0, 0.5);
  path.bezierCurveTo(-1 / 3, 0.5, -0.5, -0.25, 0, -0.5);
  return path;
})();

const STAR_PATH = (() => {
  const path = new Path2D();
  for (let i = 0; i < 10; i++) {
    const r = i % 2 ? 0.22 : 0.5;
    const a = (i * Math.PI) / 5;
    path.lineTo(Math.cos(a) * r, Math.sin(a) * r);
  }
  path.closePath();
  return path;
})();

const fillUnit = (c: CanvasRenderingContext2D, path: Path2D, size: number) => {
  c.scale(size, size);
  c.fill(path);
};

const draw = (c: CanvasRenderingContext2D, p: Particle) => {
  const fade = Math.min(1, (p.life - p.age) * 2.5);
  c.save();
  c.globalAlpha = Math.max(0, fade);
  c.fillStyle = c.strokeStyle = p.color;
  c.translate(p.x, p.y);
  switch (p.kind) {
    case 'rocket':
    case 'spark': {
      c.lineWidth = p.size;
      c.lineCap = 'round';
      // A streak along the particle's own velocity.
      c.stroke(new Path2D(`M0 0L${-p.vx * 0.035} ${-p.vy * 0.035}`));
      break;
    }
    case 'flash': {
      const r = p.size * (1 + p.age * 2);
      const glow = c.createRadialGradient(0, 0, 0, 0, 0, r);
      glow.addColorStop(0, '#ffffffcc');
      glow.addColorStop(1, '#ffffff00');
      c.globalAlpha = Math.max(0, 1 - p.age / p.life);
      c.fillStyle = glow;
      c.beginPath();
      c.arc(0, 0, r, 0, Math.PI * 2);
      c.fill();
      break;
    }
    default: {
      c.rotate(p.rot);
      // A tumbling flat shape: squash one axis as it spins.
      c.scale(1, Math.abs(Math.cos(p.rot * 0.7)) * 0.7 + 0.3);
      if (p.kind === 'petal') {
        fillUnit(c, PETAL_PATH, p.size);
      } else if (p.kind === 'star') {
        fillUnit(c, STAR_PATH, p.size * 1.2);
      } else {
        c.fillRect(-p.size / 2.6, -p.size / 2.6, p.size / 1.3, p.size / 1.3);
      }
    }
  }
  c.restore();
};

export const prefersReducedMotion = () =>
  typeof matchMedia === 'function' && matchMedia('(prefers-reduced-motion: reduce)').matches;

/**
Plays the celebration over the whole window, centred on `from` (the flower). Returns a stop function. Does nothing
when the member asked for less motion.
*/
export const celebrate = (from: { x: number; y: number }, rng: Rng = Math.random): (() => void) => {
  if (prefersReducedMotion()) {
    return () => {};
  }
  const canvas = document.createElement('canvas');
  const context = canvas.getContext('2d');
  if (!context) {
    return () => {};
  }
  canvas.setAttribute('aria-hidden', 'true');
  canvas.dataset.testid = 'supporter-celebration';
  Object.assign(canvas.style, { position: 'fixed', inset: '0', pointerEvents: 'none', zIndex: '60' });
  document.body.append(canvas);
  const resize = () => {
    canvas.width = innerWidth * devicePixelRatio;
    canvas.height = innerHeight * devicePixelRatio;
  };
  resize();
  const observer = new ResizeObserver(resize);
  observer.observe(document.documentElement);

  let particles: Particle[] = confetti(from.x, from.y, 120, rng);
  const timers = [
    [0.15, 0.25, 1],
    [0.85, 0.2, 0.9],
    [0.5, 0.12, 1.15],
  ].map(([fx, fy, scale], i) =>
    setTimeout(
      () => {
        particles.push(
          rocket(innerWidth * fx, innerHeight + 10, innerHeight * fy + 40, innerWidth * fx + rnd(rng, -60, 60), scale),
        );
      },
      250 + i * 420,
    ),
  );

  let frame = 0;
  let last = performance.now();
  let stopped = false;
  const stop = () => {
    if (stopped) {
      return;
    }
    stopped = true;
    cancelAnimationFrame(frame);
    for (const timer of timers) {
      clearTimeout(timer);
    }
    observer.disconnect();
    canvas.remove();
  };
  const started = last;
  const tick = (now: number) => {
    const dt = Math.min(0.05, (now - last) / 1000);
    last = now;
    particles = step(particles, dt, rng);
    context.setTransform(devicePixelRatio, 0, 0, devicePixelRatio, 0, 0);
    context.clearRect(0, 0, innerWidth, innerHeight);
    // Light (sparks, rockets, flashes) adds up; confetti is drawn over it normally.
    const light: Particle[] = [];
    const paper: Particle[] = [];
    for (const p of particles) {
      (p.kind === 'spark' || p.kind === 'rocket' || p.kind === 'flash' ? light : paper).push(p);
    }
    context.globalCompositeOperation = 'lighter';
    for (const p of light) {
      draw(context, p);
    }
    context.globalCompositeOperation = 'source-over';
    for (const p of paper) {
      draw(context, p);
    }
    // Rockets are still to come for the first ~1.3 s, so an empty stage then is not the end.
    if (particles.length === 0 && now - started > 1500) {
      stop();
      return;
    }
    frame = requestAnimationFrame(tick);
  };
  frame = requestAnimationFrame(tick);
  return stop;
};
