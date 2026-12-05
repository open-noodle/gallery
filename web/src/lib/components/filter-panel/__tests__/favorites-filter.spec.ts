import FavoritesFilter from '#lib/components/filter-panel/favorites-filter.svelte';
import { describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';

describe('FavoritesFilter', () => {
  it('should render All and Favorites buttons', async () => {
    const screen = await render(FavoritesFilter, { selected: undefined, onToggle: vi.fn() });
    await expect.element(screen.getByTestId('favorites-all')).toBeInTheDocument();
    await expect.element(screen.getByTestId('favorites-only')).toBeInTheDocument();
  });

  it('should highlight All when selected is undefined', async () => {
    const screen = await render(FavoritesFilter, { selected: undefined, onToggle: vi.fn() });
    const allBtn = screen.getByTestId('favorites-all').element();
    expect(allBtn.className).toContain('border-immich-primary');
  });

  it('should highlight Favorites when selected is true', async () => {
    const screen = await render(FavoritesFilter, { selected: true, onToggle: vi.fn() });
    const favBtn = screen.getByTestId('favorites-only').element();
    expect(favBtn.className).toContain('border-immich-primary');
  });

  it('should call onToggle with true when Favorites clicked', async () => {
    const onToggle = vi.fn();
    const screen = await render(FavoritesFilter, { selected: undefined, onToggle });
    await screen.getByTestId('favorites-only').click();
    expect(onToggle).toHaveBeenCalledWith(true);
  });

  it('should call onToggle with undefined when All clicked', async () => {
    const onToggle = vi.fn();
    const screen = await render(FavoritesFilter, { selected: true, onToggle });
    await screen.getByTestId('favorites-all').click();
    expect(onToggle).toHaveBeenCalledWith(undefined);
  });

  describe('shared favorites (specs/2026-12-05-shared-favorites-design.md)', () => {
    it('hides the Shared favorites chip unless the surface offers it', async () => {
      const screen = await render(FavoritesFilter, { selected: undefined, onToggle: vi.fn() });
      await expect.element(screen.getByTestId('favorites-shared')).not.toBeInTheDocument();
    });

    it('offers the Shared favorites chip and selects it with onToggle(true, true)', async () => {
      const onToggle = vi.fn();
      const screen = await render(FavoritesFilter, { selected: undefined, showShared: true, onToggle });
      await screen.getByTestId('favorites-shared').click();
      expect(onToggle).toHaveBeenCalledWith(true, true);
    });

    it('highlights Shared favorites, not Favorites, when the shared value is active', async () => {
      const screen = await render(FavoritesFilter, {
        selected: true,
        shared: true,
        showShared: true,
        onToggle: vi.fn(),
      });
      expect(screen.getByTestId('favorites-shared').element().className).toContain('border-immich-primary');
      expect(screen.getByTestId('favorites-only').element().className).not.toContain('border-immich-primary');
    });

    it('keeps an active Shared favorites chip visible even when the surface stops offering it', async () => {
      const screen = await render(FavoritesFilter, {
        selected: true,
        shared: true,
        showShared: false,
        onToggle: vi.fn(),
      });
      await expect.element(screen.getByTestId('favorites-shared')).toBeInTheDocument();
    });

    it('goes back to my favorites with onToggle(true)', async () => {
      const onToggle = vi.fn();
      const screen = await render(FavoritesFilter, { selected: true, shared: true, showShared: true, onToggle });
      await screen.getByTestId('favorites-only').click();
      expect(onToggle).toHaveBeenCalledWith(true);
    });
  });
});
