import { describe, expect, it } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import TagRow from '../rows/tag-row.svelte';

describe('tag-row', () => {
  it('renders the tag name (not value)', async () => {
    await render(TagRow, {
      props: { item: { id: 't1', name: 'beach', color: null } as never },
    });
    await expect.element(page.getByText('beach')).toBeInTheDocument();
  });

  it('renders a colored dot when tag has a color', async () => {
    const { container } = await render(TagRow, {
      props: { item: { id: 't1', name: 'beach', color: '#ff0000' } as never },
    });
    const dot = container.querySelector('[style*="background-color"]');
    expect(dot).not.toBeNull();
  });

  it('renders the fallback icon when color is null', async () => {
    const { container } = await render(TagRow, {
      props: { item: { id: 't1', name: 'beach', color: null } as never },
    });
    const dot = container.querySelector('[style*="background-color"]');
    expect(dot).toBeNull();
  });

  it('shows the parent path of a nested tag (#915)', async () => {
    await render(TagRow, {
      props: { item: { id: 't1', name: 'japan', value: 'travel/asia/japan', color: null } as never },
    });
    await expect.element(page.getByText('japan', { exact: true })).toBeInTheDocument();
    await expect.element(page.getByTestId('tag-subtitle')).toHaveTextContent('travel/asia');
  });

  it('shows no parent path for a top-level tag', async () => {
    const { container } = await render(TagRow, {
      props: { item: { id: 't1', name: 'japan', value: 'japan', color: null } as never },
    });
    expect(container.querySelector('[data-testid="tag-subtitle"]')).toBeNull();
  });

  it("names the owner of someone else's tag (#915)", async () => {
    await render(TagRow, {
      props: { item: { id: 't1', name: 'Strand', value: 'Strand', isOthers: true, ownerName: 'Anna' } as never },
    });
    await expect.element(page.getByTestId('tag-subtitle')).toHaveTextContent('Anna');
  });

  it("shows the parent path and the owner of someone else's nested tag", async () => {
    await render(TagRow, {
      props: { item: { id: 't1', name: 'japan', value: 'travel/japan', isOthers: true, ownerName: 'Anna' } as never },
    });
    await expect.element(page.getByTestId('tag-subtitle')).toHaveTextContent('travel · Anna');
  });

  it("says shared (the i18n key, untranslated in tests) for someone else's tag when the owner's name is unknown", async () => {
    await render(TagRow, {
      props: { item: { id: 't1', name: 'Strand', value: 'Strand', isOthers: true } as never },
    });
    await expect.element(page.getByTestId('tag-subtitle')).toHaveTextContent('shared');
  });

  it("shows an owner name only on a tag marked as someone else's", async () => {
    const { container } = await render(TagRow, {
      props: { item: { id: 't1', name: 'Strand', value: 'Strand', isOthers: false, ownerName: 'Anna' } as never },
    });
    expect(container.querySelector('[data-testid="tag-subtitle"]')).toBeNull();
  });

  it('does NOT set role="option"', async () => {
    const { container } = await render(TagRow, {
      props: { item: { id: 't1', name: 'x', color: null } as never },
    });
    expect(container.querySelector('[role="option"]')).toBeNull();
  });
});
