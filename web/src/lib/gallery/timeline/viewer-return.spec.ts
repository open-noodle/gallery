import { ViewerReturn } from './viewer-return';

describe('ViewerReturn', () => {
  const setup = () => {
    let top: number | undefined = 5000;
    const month = { findAssetAbsolutePosition: () => (top === undefined ? undefined : { top, height: 200 }) };
    const manager = {
      scrollTop: 4800,
      isScrollingOnLoad: false,
      scrollTo: vi.fn(),
      getTimelineMonthByAssetId: () => month,
      findTimelineMonthForAsset: () => Promise.resolve(month),
    };
    return {
      manager: manager as unknown as Parameters<ViewerReturn['restore']>[0],
      scrollTo: manager.scrollTo,
      moveTo: (value: number | undefined) => (top = value),
    };
  };

  it('keeps the photo at its height on screen when months above it loaded in the meantime', async () => {
    const { manager, scrollTo, moveTo } = setup();
    const viewerReturn = new ViewerReturn();
    viewerReturn.remember(manager, 'a');
    moveTo(6500);

    await expect(viewerReturn.restore(manager)).resolves.toBe(true);

    expect(scrollTo).toHaveBeenCalledExactlyOnceWith(6300);
    expect(manager.isScrollingOnLoad).toBe(false);
  });

  it('restores once', async () => {
    const { manager } = setup();
    const viewerReturn = new ViewerReturn();
    viewerReturn.remember(manager, 'a');
    await viewerReturn.restore(manager);

    await expect(viewerReturn.restore(manager)).resolves.toBe(false);
  });

  it('leaves the timeline alone when no photo was opened or it is gone', async () => {
    const { manager, scrollTo, moveTo } = setup();
    const viewerReturn = new ViewerReturn();
    await expect(viewerReturn.restore(manager)).resolves.toBe(false);

    viewerReturn.remember(manager, 'a');
    moveTo(undefined);
    await expect(viewerReturn.restore(manager)).resolves.toBe(false);

    expect(scrollTo).not.toHaveBeenCalled();
  });
});
