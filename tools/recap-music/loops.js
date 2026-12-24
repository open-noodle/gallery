// The five everyday loops of the recaps and memories, for a small synth of the browser's own oscillators. Written for Gallery.
// `score` says what sounds on each sixteenth. render.mjs plays them into files.
{
  const hz = (n) => 440 * 2 ** ((n - 69) / 12);
  const env = (c, t, a, peak, d) => {
    const g = c.createGain();
    g.gain.setValueAtTime(0.0001, t);
    g.gain.linearRampToValueAtTime(peak, t + a);
    g.gain.exponentialRampToValueAtTime(0.0001, t + a + d);
    return g;
  };
  const tone = (c, out, t, n, { type = 'triangle', v = 0.2, a = 0.005, d = 0.4, cut = 0, det = 0 }) => {
    const o = c.createOscillator(),
      g = env(c, t, a, v, d);
    o.type = type;
    o.frequency.value = hz(n);
    o.detune.value = det;
    let end = g;
    if (cut) {
      const f = c.createBiquadFilter();
      f.type = 'lowpass';
      f.frequency.setValueAtTime(cut, t);
      f.frequency.exponentialRampToValueAtTime(Math.max(200, cut * 0.35), t + a + d);
      g.connect(f);
      end = f;
    }
    o.connect(g);
    end.connect(out);
    o.start(t);
    o.stop(t + a + d + 0.05);
  };
  const noises = new WeakMap();
  const noise = (c, out, t, { v = 0.2, d = 0.08, type = 'highpass', f = 7000 }) => {
    if (!noises.has(c)) {
      const b = c.createBuffer(1, c.sampleRate, c.sampleRate),
        x = b.getChannelData(0);
      let r = 22222;
      for (let i = 0; i < x.length; i++) {
        r = (r * 16807) % 2147483647;
        x[i] = r / 1073741823 - 1;
      }
      noises.set(c, b);
    }
    const s = c.createBufferSource(),
      q = c.createBiquadFilter(),
      g = env(c, t, 0.001, v, d);
    s.buffer = noises.get(c);
    q.type = type;
    q.frequency.value = f;
    s.connect(q);
    q.connect(g);
    g.connect(out);
    s.start(t, 0, d + 0.1);
  };
  const kick = (c, out, t, v = 0.7) => {
    const o = c.createOscillator(),
      g = env(c, t, 0.002, v, 0.22);
    o.frequency.setValueAtTime(130, t);
    o.frequency.exponentialRampToValueAtTime(42, t + 0.12);
    o.connect(g);
    g.connect(out);
    o.start(t);
    o.stop(t + 0.3);
  };
  const clap = (c, out, t, v = 0.3) =>
    [0, 0.012, 0.024].forEach((x) => noise(c, out, t + x, { v, d: 0.1, type: 'bandpass', f: 1500 }));
  window.TRACKS = [
    {
      id: 'daylight',
      bpm: 104,
      bars: 8,
      chords: [
        [60, 64, 67, 71],
        [55, 59, 62, 67],
        [57, 60, 64, 67],
        [53, 57, 60, 64],
      ],
      score(c, o, t, k, bar, ch) {
        const up = [0, 2, 1, 3, 2, 1, 3, 2];
        if (k % 2 === 0) tone(c, o, t, ch[up[k / 2]] + 12, { v: 0.13, d: 0.5, cut: 5200 });
        if (k === 0 || k === 10) tone(c, o, t, ch[0] - 24, { type: 'sine', v: 0.34, d: 0.5 });
        if (bar > 1) {
          if (k % 8 === 0) kick(c, o, t, 0.45);
          if (k % 8 === 4) clap(c, o, t, 0.12);
          if (k % 4 === 2) noise(c, o, t, { v: 0.05 });
        }
        if (bar > 3) {
          const m = { 0: 76, 3: 79, 6: 83, 8: 79, 12: 74 }[k];
          if (m && bar % 2 === 0) tone(c, o, t, m, { type: 'sine', v: 0.12, d: 0.7 });
        }
      },
    },
    {
      id: 'neon',
      bpm: 112,
      bars: 8,
      chords: [
        [57, 60, 64, 69],
        [53, 57, 60, 65],
        [60, 64, 67, 72],
        [55, 59, 62, 67],
      ],
      score(c, o, t, k, bar, ch) {
        if (k % 2 === 0) tone(c, o, t, ch[0] - 24, { type: 'sawtooth', v: 0.16, d: 0.16, cut: 900 });
        if (k === 0)
          ch.forEach((n) =>
            [-8, 8].forEach((det) => tone(c, o, t, n, { type: 'sawtooth', v: 0.028, a: 0.08, d: 1.9, cut: 2200, det })),
          );
        if (k % 4 === 0) kick(c, o, t, 0.6);
        if (k % 8 === 4) {
          clap(c, o, t, 0.2);
        }
        if (k % 4 === 2) noise(c, o, t, { v: 0.07 });
        if (bar > 1)
          tone(c, o, t, ch[k % 4] + 12 + (k % 8 > 3 ? 12 : 0), { type: 'square', v: 0.03, d: 0.14, cut: 3800 });
      },
    },
    {
      id: 'sunday',
      bpm: 76,
      bars: 8,
      chords: [
        [53, 57, 60, 64],
        [52, 55, 59, 62],
        [50, 53, 57, 60],
        [48, 52, 55, 59],
      ],
      score(c, o, t, k, bar, ch) {
        if (k === 0 || k === 10)
          ch.forEach((n, i) => tone(c, o, t + i * 0.018, n + 12, { type: 'sine', v: k ? 0.06 : 0.1, a: 0.01, d: 1.6 }));
        if (k === 0 || k === 7) tone(c, o, t, ch[0] - 12, { v: 0.24, d: 0.7, cut: 600 });
        if (k === 0 || k === 6) kick(c, o, t, 0.4);
        if (k % 8 === 4) noise(c, o, t, { v: 0.12, d: 0.12, type: 'bandpass', f: 1900 });
        if (k % 2 === 0) noise(c, o, t + (k % 4 ? 0.03 : 0), { v: 0.025, d: 0.04 });
        const m = [{ 4: 76, 7: 79, 12: 81 }, { 2: 79, 8: 74 }, { 4: 72, 10: 76 }, { 6: 71 }][bar % 4][k];
        if (m) tone(c, o, t, m, { type: 'triangle', v: 0.08, d: 0.9, cut: 2600 });
      },
    },
    {
      id: 'stars',
      bpm: 88,
      bars: 8,
      chords: [
        [60, 67, 72, 76],
        [57, 64, 69, 72],
        [53, 60, 65, 69],
        [55, 62, 67, 71],
      ],
      score(c, o, t, k, bar, ch) {
        const p = [0, 0, 2, 0, 3, 0, 1, 0, 2, 0, 3, 0, 1, 0, 2, 0];
        if (k % 2 === 0) {
          const n = ch[p[k]] + 12;
          tone(c, o, t, n, { type: 'sine', v: 0.14, d: 1.1 });
          tone(c, o, t, n + 12, { type: 'sine', v: 0.035, d: 0.35 });
        }
        if (k === 0) tone(c, o, t, ch[0] - 12, { type: 'sine', v: 0.16, a: 0.15, d: 2.3 });
        const m = [
          { 0: 88, 6: 91 },
          { 4: 88, 12: 84 },
          { 0: 84, 6: 88 },
          { 4: 86, 12: 83 },
        ][bar % 4][k];
        if (m && bar > 3) tone(c, o, t, m, { type: 'sine', v: 0.08, d: 1.4 });
      },
    },
    {
      id: 'finish',
      bpm: 126,
      bars: 8,
      chords: [
        [50, 57, 62, 66],
        [57, 61, 64, 69],
        [59, 62, 66, 71],
        [55, 59, 62, 67],
      ],
      score(c, o, t, k, bar, ch) {
        if (k === 0 || k === 2 || k === 8 || k === 10) kick(c, o, t, 0.75);
        if (k % 8 === 4) clap(c, o, t, 0.42);
        if (k % 4 === 0 || k === 6 || k === 14)
          ch.forEach((n) => tone(c, o, t, n, { type: 'sawtooth', v: 0.045, d: k % 4 ? 0.12 : 0.26, cut: 3000 }));
        if (k % 2 === 0) tone(c, o, t, ch[0] - 12, { type: 'square', v: 0.07, d: 0.14, cut: 700 });
        if (bar > 3) {
          const m = { 0: 74, 3: 78, 6: 81, 8: 83, 11: 81, 14: 78 }[k];
          if (m) tone(c, o, t, m + (bar % 2 ? -2 : 0), { type: 'square', v: 0.045, d: 0.22, cut: 4200 });
        }
      },
    },
  ];
  // Everything between the notes and the speaker: a short echo, and a limiter so nothing clips.
  window.musicOut = (c, to) => {
    const i = c.createGain(),
      d = c.createDelay(1),
      f = c.createGain(),
      w = c.createGain(),
      l = c.createDynamicsCompressor();
    i.gain.value = 0.8;
    d.delayTime.value = 0.27;
    f.gain.value = 0.28;
    w.gain.value = 0.22;
    l.threshold.value = -10;
    l.ratio.value = 8;
    i.connect(l);
    i.connect(d);
    d.connect(f);
    f.connect(d);
    d.connect(w);
    w.connect(l);
    l.connect(to);
    return i;
  };
  window.musicStep = (c, out, tr, step, t) => {
    const { steps = 16 } = tr;
    const bar = Math.floor(step / steps) % tr.bars;
    tr.score(c, out, t, step % steps, bar, tr.chords[bar % tr.chords.length]);
  };
  // for holidays.js
  window.SYNTH = { tone, noise, kick, clap };
}
