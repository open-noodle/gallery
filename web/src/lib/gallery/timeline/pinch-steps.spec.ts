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
});
