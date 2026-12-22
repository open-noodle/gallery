// The supporter page's flowers, ported from specs/mockups/2026-12-21-supporter-prototype.html. They return SVG
// markup for {@html}; every piece of user text goes through escapeXml.

export const PETALS: Array<[colour: string, path: string]> = [
  [
    '#4E82F3',
    'M16.5215 18.7948C16.6436 18.7351 16.7638 18.6712 16.8813 18.6032C17.4263 18.286 18.155 17.9719 18.0005 18.9033C17.422 22.7332 19.1382 24.407 20.405 27.8911C21.0625 29.6412 20.7605 31.2829 19.9155 32.5651C17.4756 36.2676 11.7853 35.6156 10.1585 31.5052C8.09407 26.2891 11.3001 21.3384 16.5215 18.7948Z',
  ],
  [
    '#6FC154',
    'M16.3378 15.9009C16.4333 15.9965 16.5323 16.0887 16.6347 16.1772C17.1108 16.5877 17.64 17.171 16.6898 17.3146C12.7998 17.9583 11.7079 20.0774 8.72299 22.3364C7.23053 23.4908 5.54589 23.7161 4.04226 23.3237C-0.299532 22.1901 -1.4261 16.6777 2.05412 13.8891C6.47102 10.3503 12.2591 11.8128 16.3374 15.9009H16.3378Z',
  ],
  [
    '#ECB32A',
    'M19.0855 14.8349C19.0223 14.9536 18.9634 15.0746 18.9095 15.1974C18.6587 15.7686 18.257 16.4429 17.8241 15.6004C15.9981 12.1681 13.6075 11.8041 10.4959 9.71599C8.91598 8.67951 8.17688 7.17695 8.09292 5.65208C7.8495 1.24911 12.8434 -1.50615 16.6209 0.880936C21.4149 3.90987 21.7865 9.76475 19.0855 14.8345V14.8349Z',
  ],
  [
    '#D72D26',
    'M20.9676 17.0704C20.8332 17.0481 20.6976 17.0307 20.5616 17.0182C19.9308 16.9604 19.1532 16.7941 19.8356 16.1296C22.5972 13.3648 22.2116 11.0205 23.2731 7.47103C23.7892 5.67589 25.0171 4.52185 26.4683 3.97223C30.6599 2.38462 34.8727 6.19451 33.7272 10.458C32.2733 15.8687 26.7152 18.0249 20.9676 17.0704Z',
  ],
  [
    '#B17DFF',
    'M19.3827 19.518C19.3627 19.3857 19.338 19.2537 19.308 19.123C19.1689 18.5163 19.09 17.7391 19.9446 18.1708C23.4772 19.8941 25.6298 18.8096 29.3974 18.7037C31.2965 18.6308 32.794 19.4201 33.7754 20.6051C36.6093 24.0268 34.2191 29.1366 29.7332 29.3846C24.0407 29.6995 20.2339 25.1778 19.3827 19.518Z',
  ],
];

export const escapeXml = (text: string) =>
  text.replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;');

const OFF = 'var(--supporter-off)';
const inner = (on: boolean) => PETALS.map(([colour, d]) => `<path fill="${on ? colour : OFF}" d="${d}"/>`).join('');

/** The Gallery mark: coloured, or grey for "past". */
export const mark = (on: boolean, className = '') =>
  `<svg class="${className}" viewBox="0 0 35 35" aria-hidden="true">${inner(on)}</svg>`;

const at = (on: boolean, x: number, y: number, size: number, opacity = 1) =>
  `<g transform="translate(${x - size / 2} ${y - size / 2}) scale(${size / 35})" opacity="${opacity}">${inner(on)}</g>`;

// Where each petal's photo sits inside the 35×35 mark.
const PETAL_BOX = [
  [9, 18, 13, 17],
  [0, 12, 19, 13],
  [7, 0, 15, 17],
  [18, 3, 17, 15],
  [18, 17, 17, 13],
];

/** Flower 1: the member's own photos in the petals; a plain coloured petal where there is no photo. */
export const photosFlower = (photoUrls: string[]) => {
  const petals = PETALS.map(([colour, d], i) => {
    const [x, y, w, h] = PETAL_BOX[i];
    const url = photoUrls[i];
    const fill = url
      ? `<image href="${escapeXml(url)}" x="${x}" y="${y}" width="${w}" height="${h}" preserveAspectRatio="xMidYMid slice"/>`
      : `<rect x="0" y="0" width="35" height="35" fill="${colour}"/>`;
    return `<clipPath id="supporter-petal-${i}"><path d="${d}"/></clipPath><g clip-path="url(#supporter-petal-${i})">${fill}</g>`;
  }).join('');
  return `<svg class="supporter-mine" viewBox="0 0 35 35" aria-hidden="true">${petals}</svg><div class="supporter-few" aria-hidden="true">${mark(false).repeat(27)}</div>`;
};

/** Flower 2: the member's initial in the middle of rings of grey flowers. */
export const ringFlower = (name: string) => {
  let rings = '';
  for (const [k, [count, radius]] of [
    [11, 84],
    [16, 132],
  ].entries()) {
    for (let i = 0; i < count; i++) {
      const angle = (i / count) * 6.2832 + k * 0.13;
      rings += at(false, 170 + radius * Math.cos(angle), 170 + radius * Math.sin(angle), 38, 0.8 - k * 0.25);
    }
  }
  const c = (2 * Math.PI * 41) / 5;
  const arcs = PETALS.map(
    ([colour], i) =>
      `<circle cx="170" cy="170" r="41" fill="none" stroke="${colour}" stroke-width="5" stroke-linecap="round" stroke-dasharray="${c - 11} ${5 * c - c + 11}" transform="rotate(${i * 72 - 90} 170 170)"/>`,
  ).join('');
  const initial = escapeXml([...name.trim()][0]?.toUpperCase() ?? '?');
  return `<svg class="supporter-art supporter-round" viewBox="16 16 308 308" aria-hidden="true">${rings}<g class="supporter-pop">${arcs}<circle cx="170" cy="170" r="34" fill="#7a3b6b"/><text x="170" y="182" text-anchor="middle" fill="#fff" font-size="34" font-weight="600">${initial}</text></g></svg>`;
};

/** Flower 3: a meadow of grey flowers with the member's name on the coloured one. */
export const meadowFlower = (name: string) => {
  let meadow = '';
  for (const [k, [count, y, size, opacity]] of [
    [6, 42, 26, 0.4],
    [7, 78, 32, 0.55],
    [7, 120, 39, 0.72],
    [8, 166, 46, 0.95],
  ].entries()) {
    for (let i = 0; i < count; i++) {
      if (k === 3 && i === 4) {
        continue;
      }
      const m = count - (k === 3 ? 1 : 0);
      const j = k === 3 && i > 4 ? i - 1 : i;
      const left = Math.ceil(m / 2);
      const x =
        (j < left ? 22 + (j * 132) / (left - 1 || 1) : 286 + ((j - left) * 132) / (m - left - 1 || 1)) +
        Math.sin(i * 7.3 + k) * 7;
      const v = y + Math.sin(i * 4.7 + k * 2) * 11;
      meadow += `<path d="M${x} ${v + size * 0.4}Q${x + 4} ${(v + 215) / 2} ${x} 215" stroke="${OFF}" stroke-width="1.3" fill="none" opacity="${opacity * 0.5}"/>${at(false, x, v, size, opacity)}`;
    }
  }
  const label = escapeXml([...name.trim()].slice(0, 12).join(''));
  return `<svg class="supporter-art" viewBox="-8 0 462 215" aria-hidden="true">${meadow}<path d="M220 70Q230 145 220 215" stroke="var(--supporter-panel)" stroke-width="11" fill="none"/><path d="M220 70Q230 145 220 215" stroke="#4f9a3a" stroke-width="4" fill="none" stroke-linecap="round"/><circle cx="220" cy="54" r="47" fill="var(--supporter-panel)"/><g class="supporter-pop">${at(true, 220, 54, 84)}</g><g transform="rotate(-5 225 150)"><rect x="181" y="134" width="88" height="34" rx="7" fill="#ecb32a" stroke="var(--supporter-panel)" stroke-width="4"/><text x="225" y="158" text-anchor="middle" font-size="20" font-weight="700" fill="#1f1f1f">${label}</text></g></svg>`;
};

/** Flower 4: a field of grey flowers with one in colour (the caption is a translated string). */
export const spotFlower = () =>
  `<div class="supporter-field" aria-hidden="true">${Array.from({ length: 28 }, (_, i) =>
    i === 17 ? mark(true, 'supporter-pop') : mark(false, 'supporter-off'),
  ).join('')}</div>`;
