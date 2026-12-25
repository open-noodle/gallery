// The loops for holidays and seasons, for the synth of loops.js. Six tunes are old enough to belong to everyone: Jingle Bells (1857),
// Silent Night (1818), Auld Lang Syne (1799), Yankee Doodle (18th century), America the Beautiful (Samuel A. Ward, 1882) and Vivaldi's
// Spring (1725). The other loops and all the arrangements were written for Gallery. A quarter note is four steps; `steps` is a bar.
{
  const { tone, noise, kick, clap } = window.SYNTH;
  const bell = (c, o, t, n, v = 0.13, d = 0.9) => {
    tone(c, o, t, n, { type: 'sine', v, d });
    tone(c, o, t, n + 12, { type: 'sine', v: v * 0.3, d: d * 0.45 });
    tone(c, o, t, n + 19, { type: 'sine', v: v * 0.1, d: d * 0.2 });
  };
  const sleigh = (c, o, t, v = 0.05) => {
    noise(c, o, t, { v, d: 0.09, f: 8200 });
    noise(c, o, t + 0.035, { v: v * 0.5, d: 0.06, f: 9000 });
    [111.2, 114.7, 117.1].forEach((n) => tone(c, o, t, n, { type: 'sine', v: v * 0.22, a: 0.002, d: 0.11 }));
  };
  const C = [60, 64, 67],
    F = [57, 60, 65],
    G = [59, 62, 67],
    D7 = [60, 62, 66];
  const JINGLE = [
    { 0: 76, 4: 76, 8: 76 },
    { 0: 76, 4: 76, 8: 76 },
    { 0: 76, 4: 79, 8: 72, 14: 74 },
    { 0: 76 },
    { 0: 77, 4: 77, 8: 77, 14: 77 },
    { 0: 77, 4: 76, 8: 76, 12: 76, 14: 76 },
    { 0: 76, 4: 74, 8: 74, 12: 76 },
    { 0: 74, 8: 79 },
    { 0: 76, 4: 76, 8: 76 },
    { 0: 76, 4: 76, 8: 76 },
    { 0: 76, 4: 79, 8: 72, 14: 74 },
    { 0: 76 },
    { 0: 77, 4: 77, 8: 77, 14: 77 },
    { 0: 77, 4: 76, 8: 76, 12: 76, 14: 76 },
    { 0: 79, 4: 79, 8: 77, 12: 74 },
    { 0: 72 },
  ];
  const SILENT = [
    { 0: 67, 6: 69, 8: 67 },
    { 0: 64 },
    { 0: 67, 6: 69, 8: 67 },
    { 0: 64 },
    { 0: 74, 8: 74 },
    { 0: 71 },
    { 0: 72, 8: 72 },
    { 0: 67 },
    { 0: 69, 8: 69 },
    { 0: 72, 6: 71, 8: 69 },
    { 0: 67, 6: 69, 8: 67 },
    { 0: 64 },
    { 0: 69, 8: 69 },
    { 0: 72, 6: 71, 8: 69 },
    { 0: 67, 6: 69, 8: 67 },
    { 0: 64 },
    { 0: 74, 8: 74 },
    { 0: 77, 6: 74, 8: 71 },
    { 0: 72 },
    { 0: 76 },
    { 0: 72, 4: 67, 8: 64 },
    { 0: 67, 6: 65, 8: 62 },
    { 0: 60 },
    {},
  ];
  const SYNE = [
    { 0: 65, 6: 65, 8: 65, 12: 69 },
    { 0: 67, 6: 65, 8: 67, 12: 69 },
    { 0: 65, 6: 65, 8: 69, 12: 72 },
    { 0: 74, 12: 74 },
    { 0: 72, 6: 69, 8: 69, 12: 65 },
    { 0: 67, 6: 65, 8: 67, 12: 69 },
    { 0: 65, 6: 62, 8: 62, 12: 60 },
    { 0: 65, 12: 60 },
  ];
  const f = [53, 57, 60, 65],
    c7 = [52, 55, 58, 60],
    bb = [53, 58, 62, 65];
  const LETTER = [
      { 0: 81, 6: 79, 8: 77 },
      { 0: 74 },
      { 0: 79, 6: 77, 8: 74 },
      { 0: 72 },
      { 0: 81, 6: 82, 8: 84 },
      { 0: 81 },
      { 0: 79, 4: 77, 8: 76 },
      { 0: 77 },
    ],
    LOWER = { 84: 81, 82: 79, 81: 77, 79: 76, 77: 74, 76: 72, 74: 70, 72: 69 };
  const YANKEE = [
    { 0: 72, 2: 72, 4: 74, 6: 76, 8: 72, 10: 76, 12: 74, 14: 67 },
    { 0: 72, 2: 72, 4: 74, 6: 76, 8: 72, 12: 71 },
    { 0: 72, 2: 72, 4: 74, 6: 76, 8: 77, 10: 76, 12: 74, 14: 72 },
    { 0: 71, 2: 67, 4: 69, 6: 71, 8: 72, 12: 72 },
    { 0: 69, 3: 71, 4: 69, 6: 67, 8: 69, 10: 71, 12: 72 },
    { 0: 67, 3: 69, 4: 67, 6: 65, 8: 64, 12: 67 },
    { 0: 69, 3: 71, 4: 69, 6: 67, 8: 69, 10: 71, 12: 72, 14: 69 },
    { 0: 67, 2: 72, 4: 71, 6: 74, 8: 72, 12: 72 },
  ];
  const AMBER = [
    { 0: 67, 6: 64, 8: 64, 12: 67 },
    { 0: 67, 6: 62, 8: 62, 12: 64 },
    { 0: 65, 4: 67, 8: 69, 12: 71 },
    { 0: 67, 12: 67 },
    { 0: 67, 6: 64, 8: 64, 12: 67 },
    { 0: 67, 6: 62, 8: 62, 12: 74 },
    { 0: 73, 4: 74, 8: 76, 12: 69 },
    { 0: 74, 12: 67 },
    { 0: 76, 6: 76, 8: 74, 12: 72 },
    { 0: 72, 6: 71, 8: 71, 12: 72 },
    { 0: 74, 4: 71, 8: 69, 12: 67 },
    { 0: 72, 12: 72 },
    { 0: 72, 6: 69, 8: 69, 12: 72 },
    { 0: 72, 6: 67, 8: 67, 12: 67 },
    { 0: 69, 4: 72, 8: 67, 12: 74 },
    { 0: 72, 12: 67 },
  ];
  const E = [64, 68, 71],
    A = [64, 69, 73],
    B = [63, 66, 71],
    sun = { 0: 80, 2: 80, 4: 80, 6: 78, 7: 76, 8: 83, 14: 83, 15: 81 },
    end = { 0: 80, 2: 81, 3: 83, 4: 81, 6: 80, 8: 78, 14: 76 },
    sing = { 0: 83, 2: 81, 3: 80, 4: 81, 6: 83, 8: 85, 10: 83, 14: 76 };
  const VIVALDI = [sun, sun, end, sun, sun, end, sing, sing],
    THIRD = { 85: 81, 83: 80, 81: 78, 80: 76, 78: 75, 76: 71 };
  TRACKS.push(
    {
      id: 'sleigh',
      bpm: 184,
      bars: 16,
      set: 'holidays',
      chords: [C, C, C, C, F, C, D7, G, C, C, C, C, F, C, G, C],
      score(c, o, t, k, bar, ch) {
        const root = { [C]: 48, [F]: 41, [G]: 43, [D7]: 50 }[ch];
        if (k === 0 || k === 8) tone(c, o, t, root - (k && root > 47 ? 5 : 0), { v: 0.26, d: 0.3, cut: 700 });
        if (k === 4 || k === 12) ch.forEach((n) => tone(c, o, t, n, { v: 0.055, d: 0.16, cut: 2600 }));
        if (k % 4 === 0) sleigh(c, o, t, k % 8 ? 0.06 : 0.035);
        const m = JINGLE[bar][k];
        if (m) bell(c, o, t, m + 12, 0.13, 0.7);
      },
    },
    {
      id: 'candle',
      bpm: 112,
      bars: 24,
      steps: 12,
      set: 'holidays',
      chords: [C, C, C, C, G, G, C, C, F, F, C, C, F, F, C, C, G, G, C, C, C, G, C, C],
      score(c, o, t, k, bar, ch) {
        const root = { [C]: 48, [F]: 41, [G]: 43 }[ch];
        if (k === 0) tone(c, o, t, root, { type: 'sine', v: 0.2, a: 0.05, d: 1.5 });
        if (k % 2 === 0)
          tone(c, o, t, [ch[0], ch[1], ch[2], ch[1] + 12, ch[2], ch[1]][k / 2], {
            type: 'sine',
            v: 0.06,
            a: 0.01,
            d: 0.8,
          });
        const m = SILENT[bar][k];
        if (m) bell(c, o, t, m + 12, 0.11, 1.7);
      },
    },
    {
      id: 'midnight',
      bpm: 96,
      bars: 8,
      set: 'holidays',
      chords: [f, c7, f, bb, f, c7, bb, f],
      score(c, o, t, k, bar, ch) {
        if (k === 0)
          ch.forEach((n) =>
            [-6, 6].forEach((det) => tone(c, o, t, n, { type: 'sawtooth', v: 0.022, a: 0.12, d: 2.1, cut: 1700, det })),
          );
        if (k === 0 || k === 8) tone(c, o, t, { [f]: 41, [c7]: 36, [bb]: 46 }[ch], { type: 'sine', v: 0.28, d: 0.8 });
        if (k % 8 === 0) kick(c, o, t, 0.32);
        if (k % 8 === 4) clap(c, o, t, 0.08);
        if (k % 4 === 2) noise(c, o, t, { v: 0.035 });
        const m = SYNE[bar][k];
        if (m) {
          tone(c, o, t, m + 12, { v: 0.15, a: 0.015, d: 0.75, cut: 3600 });
          tone(c, o, t, m, { type: 'sine', v: 0.07, a: 0.02, d: 0.7 });
        }
        if (bar === 3 && k > 3 && k < 12 && k % 2 === 0) bell(c, o, t, [77, 82, 86, 89][k / 2 - 2], 0.05, 0.8);
      },
    },
    {
      id: 'moon',
      bpm: 118,
      bars: 8,
      set: 'holidays',
      chords: [
        [50, 62, 65, 69],
        [46, 58, 62, 65],
        [43, 58, 62, 67],
        [45, 61, 64, 67],
      ],
      score(c, o, t, k, bar, ch) {
        if (k % 4 === 0) tone(c, o, t, ch[0] - (k % 8 ? 5 : 0), { v: 0.38, d: 0.18, cut: 800 });
        if (k % 4 === 2) ch.slice(1).forEach((n) => tone(c, o, t, n, { type: 'square', v: 0.045, d: 0.08, cut: 2400 }));
        if (k === 4 || k === 12) noise(c, o, t, { v: 0.2, d: 0.04, type: 'bandpass', f: 1250 });
        if (bar % 2 && k === 14) noise(c, o, t, { v: 0.1, d: 0.04, type: 'bandpass', f: 900 });
        const m = [
          { 0: 74, 3: 73, 6: 74, 8: 77 },
          { 0: 74, 3: 73, 6: 74, 8: 70 },
          { 0: 79, 3: 78, 6: 79, 8: 82 },
          { 0: 81, 4: 76, 8: 73 },
        ][bar % 4][k];
        if (m) {
          tone(c, o, t, m, { type: 'sine', v: 0.17, a: 0.04, d: k === 8 ? 0.9 : 0.3 });
          tone(c, o, t, m, { type: 'sine', v: 0.07, a: 0.06, d: k === 8 ? 0.9 : 0.3, det: 14 });
        }
      },
    },
    {
      id: 'letter',
      bpm: 96,
      bars: 16,
      steps: 12,
      set: 'holidays',
      chords: [
        [53, 57, 60, 64],
        [50, 57, 60, 65],
        [55, 58, 62, 65],
        [48, 58, 60, 64],
        [53, 57, 60, 64],
        [50, 57, 60, 65],
        [48, 58, 60, 64],
        [53, 57, 60, 65],
      ],
      score(c, o, t, k, bar, ch) {
        if (k === 0) tone(c, o, t, ch[0] - 12, { type: 'sine', v: 0.3, a: 0.02, d: 1.2 });
        if (k === 4 || k === 8)
          ch.slice(1).forEach((n, i) => tone(c, o, t + i * 0.02, n, { v: 0.06, d: 0.5, cut: 2200 }));
        const m = LETTER[bar % 8][k];
        if (m) {
          bell(c, o, t, m, 0.15, 1.3);
          if (bar > 7) {
            tone(c, o, t, LOWER[m], { type: 'sine', v: 0.07, a: 0.05, d: 0.9 });
            if (k === 0) tone(c, o, t + 0.16, m + 12, { type: 'sine', v: 0.035, d: 0.9 });
          }
        }
      },
    },
    {
      id: 'parade',
      bpm: 112,
      bars: 8,
      set: 'holidays',
      chords: [
        [C, G],
        [C, G],
        [C, F],
        [G, C],
        [F, F],
        [C, C],
        [F, F],
        [G, C],
      ],
      score(c, o, t, k, bar, both) {
        const ch = both[k < 8 ? 0 : 1],
          root = { [C]: 48, [F]: 41, [G]: 43 }[ch];
        if (k % 8 === 0) {
          tone(c, o, t, root, { v: 0.3, d: 0.25, cut: 700 });
          kick(c, o, t, 0.4);
        }
        if (k % 8 === 4) ch.forEach((n) => tone(c, o, t, n, { v: 0.05, d: 0.14, cut: 2400 }));
        const drum = (v, at = 0) => noise(c, o, t + at, { v, d: 0.06, type: 'bandpass', f: 2300 });
        if (k % 4 === 0) drum(k % 8 ? 0.24 : 0.13);
        else if (k % 4 === 2) drum(0.09);
        if (k === 14 || (bar % 4 === 3 && k > 11)) {
          drum(0.08);
          drum(0.1, 7.5 / 112);
        }
        const m = YANKEE[bar][k];
        if (m) {
          tone(c, o, t, m + 12, { type: 'sine', v: 0.16, a: 0.012, d: 0.24 });
          tone(c, o, t, m + 24, { type: 'sine', v: 0.035, a: 0.012, d: 0.15 });
          if (bar > 3) tone(c, o, t, m, { v: 0.07, a: 0.01, d: 0.22, cut: 3000 });
        }
      },
    },
    {
      id: 'waves',
      bpm: 100,
      bars: 16,
      set: 'holidays',
      chords: [C, G, G, C, C, G, D7, G, C, G, G, C, F, C, F, C],
      score(c, o, t, k, bar, ch) {
        const root = { [C]: 48, [F]: 41, [G]: 43, [D7]: 38 }[ch];
        if (k === 0) {
          tone(c, o, t, root, { type: 'sine', v: 0.22, a: 0.03, d: 1.9 });
          ch.forEach((n) =>
            [-5, 5].forEach((det) => tone(c, o, t, n, { type: 'sawtooth', v: 0.016, a: 0.25, d: 2.1, cut: 1300, det })),
          );
        }
        if (k % 4 === 2) tone(c, o, t, ch[(k >> 2) % 3], { type: 'sine', v: 0.06, d: 0.7 });
        const m = AMBER[bar][k];
        if (m) {
          tone(c, o, t, m, { v: 0.16, a: 0.03, d: 0.95, cut: 2600 });
          tone(c, o, t, m - 12, { type: 'sine', v: 0.08, a: 0.05, d: 0.8 });
        }
      },
    },
    {
      id: 'spring',
      bpm: 100,
      bars: 8,
      set: 'seasons',
      chords: [
        [E, E],
        [E, E],
        [E, B],
        [E, E],
        [E, E],
        [E, B],
        [E, A],
        [E, A],
      ],
      score(c, o, t, k, bar, both) {
        // Vivaldi plays each phrase loud, then once more as an echo.
        const soft = [1, 3, 4, 5, 7].includes(bar) ? 0.7 : 1.15,
          ch = both[k < 8 ? 0 : 1],
          root = { [E]: 52, [A]: 45, [B]: 47 }[ch];
        if (k % 4 === 0) tone(c, o, t, root, { v: 0.24 * soft, d: 0.3, cut: 900 });
        if (k % 4 === 2) ch.forEach((n) => tone(c, o, t, n, { v: 0.055 * soft, d: 0.2, cut: 2600 }));
        const m = VIVALDI[bar][k];
        if (m) {
          const d = { 8: 0.8, 10: 0.55 }[k] || 0.26;
          tone(c, o, t, m, { v: 0.2 * soft, a: 0.012, d, cut: 4200 });
          tone(c, o, t, THIRD[m], { type: 'sine', v: 0.1 * soft, a: 0.015, d });
        }
        if (bar % 2 && k > 9 && k < 14)
          tone(c, o, t + 0.03, [100, 103, 100, 105][k - 10], { type: 'sine', v: 0.022, a: 0.004, d: 0.07 });
      },
    },
    {
      id: 'summer',
      bpm: 102,
      bars: 8,
      set: 'seasons',
      chords: [
        [55, 59, 62, 67],
        [54, 57, 62, 66],
        [52, 59, 64, 67],
        [48, 60, 64, 67],
      ],
      score(c, o, t, k, bar, ch) {
        if (k === 0 || k === 6 || k === 8) tone(c, o, t, ch[0] - 12, { v: 0.34, d: 0.28, cut: 750 });
        if ([4, 6, 10, 12, 14].includes(k))
          ch.slice(1).forEach((n, i) =>
            tone(c, o, t + i * 0.012, n + 12, { v: k % 8 === 4 ? 0.07 : 0.045, d: 0.13, cut: 3600 }),
          );
        if (k % 2 === 0) noise(c, o, t, { v: k % 4 ? 0.045 : 0.02, d: 0.05 });
        if (k === 0 || k === 8) kick(c, o, t, 0.35);
        if (k === 4 || k === 12) noise(c, o, t, { v: 0.09, d: 0.04, type: 'bandpass', f: 2600 });
        const m = [
          { 0: 79, 3: 81, 6: 83, 10: 86 },
          { 0: 81, 6: 78, 8: 74 },
          { 0: 76, 3: 79, 6: 83, 10: 81 },
          { 0: 79, 8: 76 },
        ][bar % 4][k];
        if (m) {
          tone(c, o, t, m, { type: 'sine', v: 0.17, a: 0.003, d: 0.55 });
          tone(c, o, t, m + 12, { type: 'sine', v: 0.07, a: 0.002, d: 0.2 });
          if (bar > 3) tone(c, o, t + 0.02, m - 12, { v: 0.05, d: 0.4, cut: 2400 });
        }
      },
    },
    {
      id: 'fall',
      bpm: 84,
      bars: 8,
      set: 'seasons',
      chords: [
        [50, 57, 62, 65],
        [46, 58, 62, 65],
        [53, 57, 60, 65],
        [48, 55, 64, 67],
      ],
      score(c, o, t, k, bar, ch) {
        if (k % 2 === 0)
          tone(c, o, t, ch[[0, 1, 2, 3, 2, 1, 3, 2][k / 2]], { v: k ? 0.13 : 0.2, a: 0.004, d: 0.75, cut: 1900 });
        if (k === 0) tone(c, o, t, ch[0] - 12, { type: 'sine', v: 0.2, a: 0.03, d: 1.9 });
        const m = [
          { 0: 81, 6: 79, 8: 77 },
          { 0: 77, 6: 76, 8: 74 },
          { 0: 72, 8: 69 },
          { 0: 67, 8: 72 },
        ][bar % 4][k];
        if (m) {
          tone(c, o, t, m, { type: 'sine', v: 0.15, a: 0.06, d: 1 });
          tone(c, o, t, m, { type: 'sine', v: 0.05, a: 0.09, d: 0.9, det: 9 });
        }
        if (bar % 4 === 3 && k > 7) {
          const n = [91, , 88, 84, , 81, 79][k - 8];
          if (n) bell(c, o, t, n, 0.035, 0.7);
        }
        if (k % 8 === 4) noise(c, o, t, { v: 0.03, a: 0.02, d: 0.16, type: 'bandpass', f: 4200 });
      },
    },
    {
      id: 'frost',
      bpm: 94,
      bars: 8,
      set: 'seasons',
      chords: [
        [57, 64, 71, 72],
        [53, 60, 67, 69],
        [60, 64, 67, 74],
        [55, 62, 67, 71],
      ],
      score(c, o, t, k, bar, ch) {
        if (k === 0) {
          tone(c, o, t, ch[0] - 12, { type: 'sine', v: 0.2, a: 0.1, d: 2.2 });
          ch.forEach((n) => tone(c, o, t, n, { v: 0.025, a: 0.3, d: 2, cut: 1500 }));
        }
        const p = [0, , 2, 3, , 1, , 2, 3, , 2, , 1, , 3][k];
        if (p !== undefined) bell(c, o, t, ch[p] + 12, 0.07, 0.8);
        if (k % 8 === 4) sleigh(c, o, t, 0.03);
        const m = [{ 0: 88, 6: 86, 8: 84 }, { 2: 81, 8: 84 }, { 0: 86, 6: 88, 12: 91 }, { 0: 86 }][bar % 4][k];
        if (m && bar > 1) bell(c, o, t, m, 0.09, 1.5);
      },
    },
  );
}
