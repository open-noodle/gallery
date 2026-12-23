#!/usr/bin/env node
// Writes the music of the recaps: node tools/recap-music/render.mjs
// Needs ffmpeg with libmp3lame, and the web package installed for its Chromium.
import { execFileSync } from 'node:child_process';
import { mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { fileURLToPath } from 'node:url';

const repo = fileURLToPath(new URL('../..', import.meta.url));
const web = process.env.WEB_DIR ?? join(repo, 'web');
const out = process.argv[2] ?? join(repo, 'web/src/lib/gallery/recap/music');
const { chromium } = createRequire(join(web, 'package.json'))('@playwright/test');

const RATE = 44_100;
// brings each to about -20 LUFS
const GAIN = { daylight: 8.5, neon: 6, sunday: 8, stars: 6.5, finish: 4 };

const browser = await chromium.launch();
const page = await browser.newPage();
await page.addScriptTag({ content: readFileSync(new URL('loops.js', import.meta.url), 'utf8') });
const tracks = await page.evaluate(() => TRACKS.map(({ id, bpm, bars }) => ({ id, bpm, bars })));
const work = mkdtempSync(join(tmpdir(), 'recap-music-'));

const list = [];
for (const { id, bpm, bars } of tracks) {
  const steps = bars * 16;
  // whole blocks of 128 samples, which is what Web Audio computes at once, so every time round is the same
  const samples = Math.round((RATE * steps * 15) / bpm / 128) * 128;
  const sound = await page.evaluate(
    async ({ id, steps, samples, rate, gain }) => {
      const track = TRACKS.find((one) => one.id === id);
      const step = samples / rate / steps;
      const context = new OfflineAudioContext(1, samples * 3 + rate, rate);
      const output = musicOut(context, context.destination);
      for (let k = 0; k < steps * 3 + 8; k++) {
        musicStep(context, output, track, k, k * step + 0.01);
      }
      // The third time round, so the echo of the end is under the start, and half a second of the fourth.
      const all = (await context.startRendering()).getChannelData(0);
      const loud = 10 ** (gain / 20);
      const [knee, top] = [0.6, 0.85];
      return Array.from(all.slice(samples * 2, samples * 3 + rate / 2), (value) => {
        // a soft limit without a memory, so the loop still closes
        const size = Math.abs(value * loud);
        return size < knee
          ? value * loud
          : Math.sign(value) * (knee + (top - knee) * Math.tanh((size - knee) / (top - knee)));
      });
    },
    { id, steps, samples, rate: RATE, gain: GAIN[id] },
  );
  const raw = join(work, `${id}.raw`);
  writeFileSync(raw, new Uint8Array(Float32Array.from(sound).buffer));
  const input = ['-f', 'f32le', '-ar', `${RATE}`, '-ac', '1', '-i', raw];
  const output = [
    '-c:a',
    'libmp3lame',
    '-b:a',
    '80k',
    '-map_metadata',
    '-1',
    '-id3v2_version',
    '0',
    '-fflags',
    '+bitexact',
  ];
  execFileSync('ffmpeg', ['-v', 'error', '-y', ...input, ...output, join(out, `${id}.mp3`)]);
  list.push(`  { "bpm": ${bpm}, "id": "${id}", "samples": ${samples} }`);
}
writeFileSync(join(out, 'tracks.json'), `[\n${list.join(',\n')}\n]\n`);

rmSync(work, { recursive: true });
await browser.close();
