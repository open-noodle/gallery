import type { AdminConfigDto } from '@immich/sdk';
import { describe, expect, it } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import PersonFitSettings from './person-fit-settings.svelte';

const makeConfig = (maxPersonDistance?: number, enabled = true) =>
  ({
    machineLearning: {
      enabled: true,
      facialRecognition: { enabled, ...(maxPersonDistance !== undefined && { maxPersonDistance }) },
    },
  }) as AdminConfigDto;

const field = () => page.getByRole('spinbutton', { name: 'admin.machine_learning_max_person_distance' });

describe('PersonFitSettings', () => {
  it('binds the field to machineLearning.facialRecognition.maxPersonDistance', async () => {
    const configToEdit = makeConfig(0);
    await render(PersonFitSettings, { configToEdit, config: makeConfig(0) });

    await expect.element(field()).toHaveValue(0);
    await field().fill('0.6');

    expect(configToEdit.machineLearning.facialRecognition.maxPersonDistance).toBe(0.6);
  });

  it('is disabled while facial recognition is off', async () => {
    await render(PersonFitSettings, { configToEdit: makeConfig(0, false), config: makeConfig(0, false) });

    await expect.element(field()).toBeDisabled();
  });

  it('is hidden against an older server that does not send the setting', async () => {
    await render(PersonFitSettings, { configToEdit: makeConfig(), config: makeConfig() });

    await expect.element(field()).not.toBeInTheDocument();
  });

  it('binds the minimum face size, and hides it against an older server', async () => {
    const withSize = () => {
      const config = makeConfig(0);
      config.machineLearning.facialRecognition.minFaceSize = 0;
      return config;
    };
    const sizeField = () => page.getByRole('spinbutton', { name: 'admin.machine_learning_min_face_size' });
    const configToEdit = withSize();
    const { unmount } = await render(PersonFitSettings, { configToEdit, config: withSize() });

    await sizeField().fill('60');
    expect(configToEdit.machineLearning.facialRecognition.minFaceSize).toBe(60);
    await unmount();

    await render(PersonFitSettings, { configToEdit: makeConfig(0), config: makeConfig(0) });
    await expect.element(field()).toBeInTheDocument();
    await expect.element(sizeField()).not.toBeInTheDocument();
  });
});
