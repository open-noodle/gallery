import {
  LIFT_SCALE,
  ORIGIN_VAR,
  SCALE_VAR,
  SETTLE_MS,
  SETTLING_ATTR,
  TITLE_LIFT_ATTR,
  TITLE_LIFT_VAR,
  installThumbnailLift,
  liftOrigin,
  liftScale,
  topEdgeRise,
} from '#lib/gallery/motion/thumbnail-lift.ts';

const box = (left: number, top: number, width: number, height: number) => ({
  left,
  top,
  width,
  height,
  right: left + width,
  bottom: top + height,
});

describe('liftOrigin', () => {
  // A 1000x800 scroll area; a 200x100 photo grows 10px sideways and 5px up and down at scale 1.1.
  const clip = box(0, 0, 1000, 800);

  it('grows from the centre with room on every side', () => {
    expect(liftOrigin(box(400, 300, 200, 100), clip)).toBe('center center');
  });

  it('anchors on the edge that would cut it off', () => {
    expect(liftOrigin(box(0, 300, 200, 100), clip)).toBe('left center');
    expect(liftOrigin(box(800, 300, 200, 100), clip)).toBe('right center');
    expect(liftOrigin(box(400, 2, 200, 100), clip)).toBe('center top');
    expect(liftOrigin(box(0, 700, 200, 100), clip)).toBe('left bottom');
  });

  it('stays centred when both sides of an axis are tight', () => {
    expect(liftOrigin(box(0, 300, 1000, 100), clip)).toBe('center center');
  });
});

describe('topEdgeRise', () => {
  it('rises by half the growth from the centre, all of it from the bottom, none from the top', () => {
    expect(topEdgeRise('center center', 200)).toBeCloseTo(10);
    expect(topEdgeRise('left bottom', 200)).toBeCloseTo(20);
    expect(topEdgeRise('right top', 200)).toBe(0);
  });
});

describe('liftScale', () => {
  it('is the full lift with room above and below', () => {
    expect(liftScale('center center', 200, Infinity, Infinity)).toBeCloseTo(LIFT_SCALE);
    expect(liftScale('center center', 200, 10, 10)).toBeCloseTo(LIFT_SCALE);
  });

  it('grows only into the free space on the side it grows to', () => {
    expect(liftScale('center bottom', 200, 10, 0)).toBeCloseTo(1.05);
    expect(liftScale('center top', 200, 0, 10)).toBeCloseTo(1.05);
    expect(liftScale('center center', 200, 5, 100)).toBeCloseTo(1.05);
  });

  it('never shrinks a photo', () => {
    expect(liftScale('center bottom', 200, -5, 0)).toBe(1);
  });
});

describe('installThumbnailLift', () => {
  beforeEach(() => vi.useFakeTimers());
  afterEach(() => {
    vi.useRealTimers();
    document.body.replaceChildren();
  });

  const setup = () => {
    document.body.innerHTML =
      '<div data-thumbnail-focus-container id="photo"><div><img id="img" /></div></div><p id="outside"></p>';
    return {
      photo: document.querySelector('#photo')!,
      img: document.querySelector('#img')!,
      outside: document.querySelector('#outside')!,
    };
  };

  const leave = (from: Element, to: Element) =>
    from.dispatchEvent(new MouseEvent('mouseout', { bubbles: true, relatedTarget: to }));

  it('marks a photo as settling while it shrinks back, then clears it', () => {
    const { photo, img, outside } = setup();
    const uninstall = installThumbnailLift();

    leave(img, outside);
    expect(photo.hasAttribute(SETTLING_ATTR)).toBe(true);

    vi.advanceTimersByTime(SETTLE_MS);
    expect(photo.hasAttribute(SETTLING_ATTR)).toBe(false);
    uninstall();
  });

  it('sets the growth anchor when the pointer enters a photo', () => {
    const { photo, img, outside } = setup();
    vi.spyOn(Element.prototype, 'getBoundingClientRect').mockReturnValue(box(0, 300, 200, 100) as DOMRect);
    const uninstall = installThumbnailLift();

    img.dispatchEvent(new MouseEvent('mouseover', { bubbles: true, relatedTarget: outside }));
    expect((photo as HTMLElement).style.getPropertyValue(ORIGIN_VAR)).toBe('left center');
    uninstall();
    vi.restoreAllMocks();
  });

  // Days as Month.svelte lays them out: a 48px header whose 20px line of text has 18px above it and 10px below.
  const day = (id: string, left: number, top: number, height: number) =>
    `<section data-testid="timeline-day" id="${id}" style="position:absolute;left:${left}px;top:${top}px;width:200px">
      <div style="box-sizing:border-box;height:48px;padding:18px 0 10px;font-size:14px;line-height:20px">
        <span title="date" style="display:block;height:20px;overflow:hidden;white-space:nowrap">Sun, Nov 23</span>
      </div>
      <div data-image-grid style="height:${height}px">
        <div data-thumbnail-focus-container style="width:200px;height:${height}px"><div><img /></div></div>
      </div>
    </section>`;

  const setupDays = (scrollHeight: number, ...days: string[]) => {
    document.body.innerHTML = `<div style="position:fixed;inset:0 auto auto 0;width:900px;height:${scrollHeight}px;overflow:hidden">
      <div>${days.join('')}</div></div><p id="outside"></p>`;
    const get = (id: string) => document.querySelector<HTMLElement>(`#${id}`)!;
    return {
      get,
      photo: (id: string) => get(id).querySelector<HTMLElement>('[data-thumbnail-focus-container]')!,
      enter: (id: string) =>
        get(id)
          .querySelector('img')!
          .dispatchEvent(new MouseEvent('mouseover', { bubbles: true, relatedTarget: get('outside') })),
    };
  };

  it("moves the day's date up with a first-row photo, and back when it is left", () => {
    const { get, photo, enter } = setupDays(600, day('a', 300, 100, 200));
    const uninstall = installThumbnailLift();

    enter('a');
    expect(photo('a').style.getPropertyValue(SCALE_VAR)).toBe('1.1000');
    expect(get('a').hasAttribute(TITLE_LIFT_ATTR)).toBe(true);
    expect(get('a').style.getPropertyValue(TITLE_LIFT_VAR)).toBe('10.0px');

    leave(get('a').querySelector('img')!, get('outside'));
    expect(get('a').hasAttribute(TITLE_LIFT_ATTR)).toBe(false);
    uninstall();
  });

  it("moves only its own day's date, and passes below the date beside it", () => {
    const { get, photo, enter } = setupDays(600, day('a', 0, 100, 300), day('beside', 212, 100, 300));
    const uninstall = installThumbnailLift();

    // Against the left edge a full lift grows 20px to the right, over the 12px gap and the next date.
    enter('a');
    expect(get('a').hasAttribute(TITLE_LIFT_ATTR)).toBe(true);
    expect(get('beside').hasAttribute(TITLE_LIFT_ATTR)).toBe(false);

    const range = document.createRange();
    range.selectNodeContents(get('beside').querySelector('[title]')!);
    const scale = Number(photo('a').style.getPropertyValue(SCALE_VAR));
    const rise = topEdgeRise(photo('a').style.getPropertyValue(ORIGIN_VAR), 300, scale);
    expect(photo('a').getBoundingClientRect().top - rise).toBeGreaterThanOrEqual(
      range.getBoundingClientRect().bottom - 0.1,
    );
    expect(scale).toBeGreaterThan(1.03);
    expect(scale).toBeLessThan(LIFT_SCALE);
    uninstall();
  });

  it('grows in full where the date beside it is out of reach', () => {
    const { photo, enter } = setupDays(600, day('a', 0, 120, 300), day('beside', 224, 120, 300));
    const uninstall = installThumbnailLift();

    enter('a');
    expect(photo('a').style.getPropertyValue(SCALE_VAR)).toBe('1.1000');
    uninstall();
  });

  it("leaves the date where it is for a photo further along the day's first row", () => {
    const { get, enter } = setupDays(600, day('a', 100, 100, 200));
    const grid = get('a').querySelector<HTMLElement>('[data-image-grid]')!;
    const thumbnail = grid.querySelector<HTMLElement>('[data-thumbnail-focus-container]')!;
    const uninstall = installThumbnailLift();

    // The date is about 70px wide, and its checkbox pushes it 32px along while the day is hovered.
    grid.style.paddingLeft = '150px';
    enter('a');
    expect(get('a').hasAttribute(TITLE_LIFT_ATTR)).toBe(false);
    expect(thumbnail.style.getPropertyValue(SCALE_VAR)).toBe('1.1000');
    leave(thumbnail.querySelector('img')!, get('outside'));

    grid.style.paddingLeft = '90px';
    enter('a');
    expect(get('a').hasAttribute(TITLE_LIFT_ATTR)).toBe(true);
    uninstall();
  });

  it('grows a tall photo less, and its date moves no further than its header', () => {
    // The photo ends at the bottom of the view, so all of its growth goes up: 40px in full, 24px without reaching the date.
    const { get, photo, enter } = setupDays(548, day('a', 300, 100, 400));
    const uninstall = installThumbnailLift();

    enter('a');
    expect(photo('a').style.getPropertyValue(ORIGIN_VAR)).toBe('center bottom');
    expect(Number(photo('a').style.getPropertyValue(SCALE_VAR))).toBeCloseTo(1.06, 1);
    expect(Number(get('a').style.getPropertyValue(TITLE_LIFT_VAR).replace('px', ''))).toBeLessThanOrEqual(20);
    uninstall();
  });

  it('ignores moves between parts of the same photo', () => {
    const { photo, img } = setup();
    const uninstall = installThumbnailLift();

    leave(img, photo);
    expect(photo.hasAttribute(SETTLING_ATTR)).toBe(false);
    uninstall();
  });

  it('restarts the countdown when the photo is left again', () => {
    const { photo, img, outside } = setup();
    const uninstall = installThumbnailLift();

    leave(img, outside);
    vi.advanceTimersByTime(SETTLE_MS - 50);
    leave(img, outside);
    vi.advanceTimersByTime(100);
    expect(photo.hasAttribute(SETTLING_ATTR)).toBe(true);
    uninstall();
  });
});
