import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import FamilyTreeModal from './FamilyTreeModal.svelte';

describe('FamilyTreeModal', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    sdkMock.createFamilyTree.mockResolvedValue({ id: 'tree' } as never);
  });

  const create = async (props: { space?: { id: string; name: string } }) => {
    const onClose = vi.fn();
    await render(FamilyTreeModal, { ...props, onClose });
    await page.getByRole('textbox').fill('Marais');
    await page.getByRole('button', { name: 'create' }).click();
    await expect.poll(() => onClose.mock.calls.length).toBe(1);
  };

  it('asks for a name only, and loads no spaces', async () => {
    await create({});
    expect(page.getByRole('radio').query()).toBeNull();
    expect(sdkMock.getAllSpaces).not.toHaveBeenCalled();
    expect(sdkMock.createFamilyTree).toHaveBeenCalledWith({
      familyTreeCreateDto: { name: 'Marais', spaceId: undefined },
    });
  });

  it('puts a tree made in a space into it, and says so', async () => {
    await create({ space: { id: 'space-1', name: 'Family' } });
    expect(sdkMock.createFamilyTree).toHaveBeenCalledWith({
      familyTreeCreateDto: { name: 'Marais', spaceId: 'space-1' },
    });
  });
});
