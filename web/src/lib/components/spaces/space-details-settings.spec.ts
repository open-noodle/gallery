import { UserAvatarColor, type SharedSpaceResponseDto } from '@immich/sdk';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import SpaceDetailsSettings from './space-details-settings.svelte';

const { updateSpaceDetailsMock, invalidateAllMock } = vi.hoisted(() => ({
  updateSpaceDetailsMock: vi.fn(),
  invalidateAllMock: vi.fn().mockResolvedValue(undefined),
}));
vi.mock('#lib/services/space.service.js', () => ({ updateSpaceDetails: updateSpaceDetailsMock }));
vi.mock('$app/navigation', async () => ({
  ...(await import('#test/unit/mocks/app-navigation.ts')),
  invalidateAll: invalidateAllMock,
}));

const space = (o: Partial<SharedSpaceResponseDto> = {}): SharedSpaceResponseDto =>
  ({
    id: 's1',
    name: 'Family Trip',
    description: 'Our holiday photos',
    color: UserAvatarColor.Blue,
    ...o,
  }) as never;

const nameInput = () => page.getByTestId('space-edit-name');
const descriptionInput = () => page.getByTestId('space-edit-description');
const saveButton = () => page.getByTestId('space-details-save');

beforeEach(() => {
  vi.clearAllMocks();
  updateSpaceDetailsMock.mockResolvedValue(true);
});

describe('SpaceDetailsSettings', () => {
  it('prefills every field from the space', async () => {
    await render(SpaceDetailsSettings, { space: space() });

    await expect.element(nameInput()).toHaveValue('Family Trip');
    await expect.element(descriptionInput()).toHaveValue('Our holiday photos');
    await expect.element(page.getByTestId('color-swatch-blue')).toBeInTheDocument();
  });

  it('labels the color choice', async () => {
    await render(SpaceDetailsSettings, { space: space() });

    await expect.element(page.getByRole('group', { name: 'color' })).toBeInTheDocument();
  });

  it('treats a null description as an empty field rather than the string "null"', async () => {
    await render(SpaceDetailsSettings, { space: space({ description: null }) });

    await expect.element(descriptionInput()).toHaveValue('');
  });

  it('keeps Save off until something changed', async () => {
    await render(SpaceDetailsSettings, { space: space() });

    await expect.element(saveButton()).toBeDisabled();

    await userEvent.fill(nameInput(), 'Renamed Trip');
    await expect.element(saveButton()).not.toBeDisabled();
  });

  it('saves the edited name and revalidates, omitting the untouched description', async () => {
    await render(SpaceDetailsSettings, { space: space() });

    await userEvent.fill(nameInput(), 'Renamed Trip');
    await userEvent.click(saveButton());

    await vi.waitFor(() => {
      expect(updateSpaceDetailsMock).toHaveBeenCalledWith('s1', {
        name: 'Renamed Trip',
        color: UserAvatarColor.Blue,
      });
    });
    await vi.waitFor(() => expect(invalidateAllMock).toHaveBeenCalled());
  });

  it('omits the description key on a pure rename of a space whose description is null', async () => {
    await render(SpaceDetailsSettings, { space: space({ description: null }) });

    await userEvent.fill(nameInput(), 'Renamed Trip');
    await userEvent.click(saveButton());

    await vi.waitFor(() => {
      expect(updateSpaceDetailsMock).toHaveBeenCalledWith('s1', {
        name: 'Renamed Trip',
        color: UserAvatarColor.Blue,
      });
    });
    const [, dto] = updateSpaceDetailsMock.mock.calls[0];
    expect(dto).not.toHaveProperty('description');
  });

  it('trims surrounding whitespace from the name before sending', async () => {
    await render(SpaceDetailsSettings, { space: space() });

    await userEvent.fill(nameInput(), '  Padded Name  ');
    await userEvent.click(saveButton());

    await vi.waitFor(() => {
      expect(updateSpaceDetailsMock).toHaveBeenCalledWith('s1', expect.objectContaining({ name: 'Padded Name' }));
    });
  });

  it('sends an emptied description as an empty string, not undefined', async () => {
    await render(SpaceDetailsSettings, { space: space() });

    await userEvent.fill(descriptionInput(), '');
    await userEvent.click(saveButton());

    await vi.waitFor(() => {
      expect(updateSpaceDetailsMock).toHaveBeenCalledWith('s1', expect.objectContaining({ description: '' }));
    });
  });

  it('sends the selected color', async () => {
    await render(SpaceDetailsSettings, { space: space() });

    // Targeted by data-testid, not aria-label: the ColorPicker's labels are raw lowercase
    // enum values, a pre-existing a11y wart this component does not own.
    await userEvent.click(page.getByTestId('color-swatch-green'));
    await userEvent.click(saveButton());

    await vi.waitFor(() => {
      expect(updateSpaceDetailsMock).toHaveBeenCalledWith(
        's1',
        expect.objectContaining({ color: UserAvatarColor.Green }),
      );
    });
  });

  it('turns Save off again once the saved values come back', async () => {
    const { rerender } = await render(SpaceDetailsSettings, { space: space() });

    await userEvent.fill(nameInput(), 'Renamed Trip');
    await userEvent.click(saveButton());
    await vi.waitFor(() => expect(invalidateAllMock).toHaveBeenCalled());
    await rerender({ space: space({ name: 'Renamed Trip' }) });

    await expect.element(saveButton()).toBeDisabled();
  });

  it('disables save for an empty name', async () => {
    await render(SpaceDetailsSettings, { space: space() });

    await userEvent.fill(nameInput(), '');

    await expect.element(saveButton()).toBeDisabled();
  });

  it('disables save for a whitespace-only name, which native `required` would let through', async () => {
    await render(SpaceDetailsSettings, { space: space() });

    await userEvent.fill(nameInput(), ' '.repeat(3));

    await expect.element(saveButton()).toBeDisabled();
  });

  it('re-enables save once a valid name is restored', async () => {
    await render(SpaceDetailsSettings, { space: space() });

    await userEvent.fill(nameInput(), '');
    await expect.element(saveButton()).toBeDisabled();

    await userEvent.fill(nameInput(), 'Back');
    await expect.element(saveButton()).not.toBeDisabled();
  });

  it('caps the inputs at the server bounds so an over-length value cannot be submitted', async () => {
    await render(SpaceDetailsSettings, { space: space() });

    await expect.element(nameInput()).toHaveAttribute('maxlength', '100');
    await expect.element(descriptionInput()).toHaveAttribute('maxlength', '500');
  });

  it('keeps the edits and does not revalidate when the save fails', async () => {
    updateSpaceDetailsMock.mockResolvedValue(false);
    await render(SpaceDetailsSettings, { space: space() });

    await userEvent.fill(nameInput(), 'Renamed Trip');
    await userEvent.click(saveButton());

    await vi.waitFor(() => expect(updateSpaceDetailsMock).toHaveBeenCalled());
    await expect.element(nameInput()).toHaveValue('Renamed Trip');
    await expect.element(saveButton()).not.toBeDisabled();
    expect(invalidateAllMock).not.toHaveBeenCalled();
  });

  it('disables Save while a save is in flight, guarding against a double-click', async () => {
    let resolveUpdate: (value: boolean) => void = () => {};
    updateSpaceDetailsMock.mockImplementation(
      () =>
        new Promise<boolean>((resolve) => {
          resolveUpdate = resolve;
        }),
    );
    await render(SpaceDetailsSettings, { space: space() });

    await userEvent.fill(nameInput(), 'Renamed Trip');
    await userEvent.click(saveButton());

    await expect.element(saveButton()).toBeDisabled();

    resolveUpdate(true);
    await vi.waitFor(() => expect(invalidateAllMock).toHaveBeenCalled());
  });
});
