/** The color behind `element`: pages differ, and what is pinned over the cards has to blend in with its page. */
export const colorBehind = (element: Element) => {
  for (let parent = element.parentElement; parent; parent = parent.parentElement) {
    const { backgroundColor } = getComputedStyle(parent);
    if (backgroundColor !== 'transparent' && backgroundColor !== 'rgba(0, 0, 0, 0)') {
      return backgroundColor;
    }
  }
  return 'var(--color-light)';
};

/** What scrolls `element`; undefined when the page itself does. */
export const scrollParentOf = (element: Element) => {
  for (let parent = element.parentElement; parent && parent !== document.body; parent = parent.parentElement) {
    if (/auto|scroll/.test(getComputedStyle(parent).overflowY)) {
      return parent;
    }
  }
};
