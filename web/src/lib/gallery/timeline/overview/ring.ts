import { ease } from '#lib/gallery/motion/tokens.ts';

/** How long a target may take to be drawn after the scroll that brings it into view. */
const MAX_FRAMES = 60;

const ring = (target: Element, { className, duration }: { className: string; duration: number }) => {
  const overlay = document.createElement('div');
  overlay.setAttribute('aria-hidden', 'true');
  overlay.dataset.testid = 'overview-ring';
  overlay.className = `pointer-events-none absolute z-30 border-4 border-primary ${className}`;
  target.append(overlay);
  const animation = overlay.animate(
    [{ opacity: 0 }, { opacity: 1, offset: 0.15 }, { opacity: 1, offset: 0.65 }, { opacity: 0 }],
    {
      duration,
      delay: 200,
      easing: ease.standard,
      fill: 'both',
    },
  );
  const remove = () => overlay.remove();
  void animation.finished.catch(() => {}).then(remove);
};

const whenDrawn = (scope: ParentNode, selector: string, action: (target: Element) => void, frame = 0) => {
  const target = scope.querySelector(selector);
  if (target) {
    action(target);
  } else if (frame < MAX_FRAMES) {
    requestAnimationFrame(() => whenDrawn(scope, selector, action, frame + 1));
  }
};

/** Points out the photo that was clicked on a month card, once All has drawn it. */
export const ringPhoto = (scope: ParentNode, assetId: string) =>
  whenDrawn(scope, `[data-asset="${CSS.escape(assetId)}"]`, (target) =>
    ring(target, { className: 'inset-0', duration: 1800 }),
  );

/** Points out the month whose bar was clicked on a year card. */
export const ringMonth = (scope: ParentNode, { year, month }: { year: number; month: number }) =>
  whenDrawn(scope, `[data-period-year="${year}"][data-period-month="${month}"]`, (target) =>
    ring(target, { className: '-inset-1.5 rounded-[26px]', duration: 2600 }),
  );
