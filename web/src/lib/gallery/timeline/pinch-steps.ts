/** Pinch distance that makes a step. */
const PINCH_STEP = 1.25;

type Point = { x: number; y: number };

/**
Steps in size by pinching: with two fingers, on a trackpad, or with Ctrl and the wheel, which is also what a trackpad
pinch sends. `step` gets 1 for larger, -1 for smaller, and where on the screen it happened.
*/
export const pinchSteps = (step: (direction: 1 | -1, at: Point) => void) => (element: HTMLElement) => {
  let scale = 1;
  let distance = 0;
  let rest: ReturnType<typeof setTimeout> | undefined;

  const pinch = (factor: number, at: Point) => {
    scale *= factor;
    if (scale > PINCH_STEP || scale < 1 / PINCH_STEP) {
      step(scale > 1 ? 1 : -1, at);
      scale = 1;
    }
  };
  const onWheel = (event: WheelEvent) => {
    if (!event.ctrlKey) {
      return;
    }
    event.preventDefault();
    pinch(Math.exp(-event.deltaY * 0.01), { x: event.clientX, y: event.clientY });
    clearTimeout(rest);
    rest = setTimeout(() => (scale = 1), 180);
  };
  // Touch events exist wherever there is a touchscreen, which is all they are needed for.
  /* eslint-disable tscompat/tscompat */
  const onTouch = (event: TouchEvent) => {
    if (event.touches.length !== 2) {
      distance = 0;
      scale = 1;
      element.removeEventListener('touchmove', onTouch);
      return;
    }
    // Only while there are two fingers. A listener that may stop a scroll makes the browser wait for the page before
    // each one, and most scrolls take one finger.
    element.addEventListener('touchmove', onTouch, { passive: false });
    // Keeps the page still under the pinch, unless the browser has already taken it for a scroll.
    if (event.type === 'touchmove' && event.cancelable) {
      event.preventDefault();
    }
    const [a, b] = event.touches;
    const next = Math.hypot(a.clientX - b.clientX, a.clientY - b.clientY);
    if (distance > 0) {
      pinch(next / distance, { x: (a.clientX + b.clientX) / 2, y: (a.clientY + b.clientY) / 2 });
    }
    distance = next;
  };
  /* eslint-enable tscompat/tscompat */

  // Safari on a Mac reports a trackpad pinch in its own way, and has no touch events that would count it twice.
  let gestureScale = 1;
  const onGesture = (event: Event) => {
    if ('ontouchstart' in globalThis || !('scale' in event) || typeof event.scale !== 'number') {
      return;
    }
    event.preventDefault();
    if (event.type === 'gesturestart') {
      scale = 1;
    } else {
      const { clientX: x, clientY: y } = event as unknown as { clientX: number; clientY: number };
      pinch(event.scale / gestureScale, { x, y });
    }
    gestureScale = event.scale;
  };

  // Scrolling is the browser's, pinching is not: without this it would zoom the page.
  const { touchAction } = element.style;
  element.style.touchAction = 'pan-x pan-y';
  // Has to be able to stop the page from zooming, which Ctrl and the wheel would do.
  element.addEventListener('wheel', onWheel, { passive: false });
  element.addEventListener('touchstart', onTouch, { passive: true });
  element.addEventListener('touchend', onTouch);
  element.addEventListener('touchcancel', onTouch);
  element.addEventListener('gesturestart', onGesture);
  element.addEventListener('gesturechange', onGesture);
  return () => {
    clearTimeout(rest);
    element.removeEventListener('wheel', onWheel);
    element.removeEventListener('touchstart', onTouch);
    element.removeEventListener('touchmove', onTouch);
    element.removeEventListener('touchend', onTouch);
    element.removeEventListener('touchcancel', onTouch);
    element.style.touchAction = touchAction;
    element.removeEventListener('gesturestart', onGesture);
    element.removeEventListener('gesturechange', onGesture);
  };
};
