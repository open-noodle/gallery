import { pinchSteps } from './pinch-steps';

describe('pinchSteps', () => {
  const setup = () => {
    const element = document.createElement('div');
    const step = vi.fn();
    const stop = pinchSteps(step)(element);
    const wheel = (deltaY: number, ctrlKey = true) => {
      const event = new WheelEvent('wheel', { deltaY, ctrlKey, clientX: 40, clientY: 50, cancelable: true });
      element.dispatchEvent(event);
      return event;
    };
    return { step, stop, wheel };
  };

  it('steps once a pinch is far enough, with its place', () => {
    const { step, wheel } = setup();
    expect(wheel(-15).defaultPrevented).toBe(true);
    expect(step).not.toHaveBeenCalled();
    wheel(-15);
    expect(step).toHaveBeenCalledExactlyOnceWith(1, { x: 40, y: 50 });
    wheel(30);
    expect(step).toHaveBeenLastCalledWith(-1, { x: 40, y: 50 });
  });

  it('leaves scrolling alone', () => {
    const { step, wheel } = setup();
    expect(wheel(-300, false).defaultPrevented).toBe(false);
    expect(step).not.toHaveBeenCalled();
  });

  it('stops listening', () => {
    const { step, stop, wheel } = setup();
    stop();
    wheel(-300);
    expect(step).not.toHaveBeenCalled();
  });

  describe('with two fingers', () => {
    const touch = (element: HTMLElement, type: string, ...xs: number[]) => {
      const touches = xs.map((clientX, identifier) => new Touch({ identifier, target: element, clientX, clientY: 0 }));
      const event = new TouchEvent(type, { touches, cancelable: true });
      element.dispatchEvent(event);
      return event;
    };

    it('steps with the fingers, and keeps the page still under them', () => {
      const element = document.createElement('div');
      const step = vi.fn();
      pinchSteps(step)(element);
      touch(element, 'touchstart', 100);
      touch(element, 'touchstart', 100, 200);
      expect(touch(element, 'touchmove', 80, 220).defaultPrevented).toBe(true);
      expect(step).toHaveBeenCalledExactlyOnceWith(1, { x: 150, y: 0 });
    });

    it('never makes a scroll with one finger wait, also after a pinch', () => {
      const element = document.createElement('div');
      const listening = new Map<string, unknown>();
      const add = element.addEventListener.bind(element);
      const remove = element.removeEventListener.bind(element);
      element.addEventListener = (type: string, listener: EventListenerOrEventListenerObject, options?: unknown) => {
        listening.set(type, options);
        add(type, listener, options as AddEventListenerOptions);
      };
      element.removeEventListener = (type: string, listener: EventListenerOrEventListenerObject) => {
        listening.delete(type);
        remove(type, listener);
      };
      const stop = pinchSteps(vi.fn())(element);
      expect(listening.get('touchstart')).toEqual({ passive: true });
      expect(listening.has('touchmove')).toBe(false);
      expect(element.style.touchAction).toBe('pan-x pan-y');

      touch(element, 'touchstart', 100, 200);
      expect(listening.has('touchmove')).toBe(true);
      touch(element, 'touchend', 100);
      expect(listening.has('touchmove')).toBe(false);

      stop();
      expect(listening.size).toBe(0);
      expect(element.style.touchAction).toBe('');
    });
  });
});
