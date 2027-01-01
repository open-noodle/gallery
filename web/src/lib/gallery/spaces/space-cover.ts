const collapseThreshold = 64;

export function shouldCollapseSpaceCover(
  scrollTop: number,
  scroller: Pick<HTMLElement, 'scrollHeight' | 'clientHeight'> | undefined,
  coverHeight: number,
): boolean {
  if (scrollTop <= collapseThreshold) {
    return false;
  }
  return !scroller || scroller.scrollHeight - scroller.clientHeight - coverHeight > collapseThreshold;
}

export function spaceCoverCollapsed(spaceId: string, searching: boolean, scrollTop: number): boolean {
  const id = CSS.escape(spaceId);
  const cover = document.querySelector<HTMLElement>(`#space-cover-${id}`);
  const scroller = searching
    ? document.querySelector<HTMLElement>(`#space-results-${id}`)
    : document.querySelector('#virtual-timeline')?.parentElement;
  return shouldCollapseSpaceCover(scrollTop, scroller ?? undefined, cover?.offsetHeight ?? 0);
}
