import type { AdminConfigDto } from '@immich/sdk';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page } from 'vitest/browser';
import PersonCoverSettings from './person-cover-settings.svelte';

const makeConfig = (covers?: { enabled: boolean }) =>
  ({
    machineLearning: { enabled: true, facialRecognition: { enabled: true, ...(covers && { covers }) } },
  }) as AdminConfigDto;

const coverSwitch = () => page.getByRole('switch', { name: 'admin.machine_learning_person_covers_setting' });

// Settings locked by the config file or an environment variable (per-setting config locks).
const lockedKeys = vi.hoisted(() => new Set<string>());
vi.mock(import('#lib/queries/config-admin.query.js'), async (importOriginal) => ({
  ...(await importOriginal()),
  createAdminConfigField: ((key: () => string | undefined) => ({
    field: undefined,
    get isLocked() {
      const name = key();
      return name !== undefined && lockedKeys.has(name);
    },
  })) as never,
}));

describe('PersonCoverSettings', () => {
  beforeEach(() => lockedKeys.clear());

  it('binds the switch to machineLearning.facialRecognition.covers.enabled', async () => {
    const configToEdit = makeConfig({ enabled: true });
    await render(PersonCoverSettings, { configToEdit });

    await expect.element(coverSwitch()).toBeChecked();
    await coverSwitch().click();

    expect(configToEdit.machineLearning.facialRecognition.covers?.enabled).toBe(false);
  });

  it('disables the switch when it is set outside the database', async () => {
    lockedKeys.add('machineLearning.facialRecognition.covers.enabled');
    await render(PersonCoverSettings, { configToEdit: makeConfig({ enabled: true }) });

    await expect.element(coverSwitch()).toBeDisabled();
  });

  it('hides the switch against an older server that sends no covers block', async () => {
    await render(PersonCoverSettings, { configToEdit: makeConfig() });

    await expect.element(coverSwitch()).not.toBeInTheDocument();
  });
});
