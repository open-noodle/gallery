/**
A still copy of a view, laid over it while the view rebuilds itself, so a reload never shows through as a blank.
It keeps ids and classes (the styles hang off them) and drops whatever would let code, tests or the keyboard
take it for the live view.
*/

const HOOKS = ['data-testid', 'data-asset', 'data-thumbnail-focus-container', 'data-id'];

export const holdView = (live: HTMLElement): HTMLElement => {
  const copy = live.cloneNode(true) as HTMLElement;
  for (const element of [copy, ...copy.querySelectorAll('*')]) {
    for (const hook of HOOKS) {
      element.removeAttribute(hook);
    }
  }
  for (const element of copy.querySelectorAll('a[href], button, input, [tabindex]')) {
    element.setAttribute('tabindex', '-1');
  }
  copy.setAttribute('aria-hidden', 'true');
  copy.classList.add('gallery-held-view', 'absolute', 'inset-0', 'z-20', 'bg-light');
  live.after(copy);

  // Scroll positions and canvas pixels do not clone, and only take once the copy is in the document.
  const copies = copy.querySelectorAll('*');
  for (const [index, original] of live.querySelectorAll('*').entries()) {
    const element = copies[index];
    element.scrollTop = original.scrollTop;
    element.scrollLeft = original.scrollLeft;
    if (original instanceof HTMLCanvasElement && original.width > 0 && original.height > 0) {
      (element as HTMLCanvasElement).getContext('2d')?.drawImage(original, 0, 0);
    }
  }
  return copy;
};
