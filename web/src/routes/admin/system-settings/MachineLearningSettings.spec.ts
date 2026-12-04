import { ConfigSource, type AdminConfigDto, type AdminConfigFieldDto } from '@immich/sdk';
import { beforeEach, describe, expect, it, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';
import MachineLearningSettings from './MachineLearningSettings.svelte';

type FacialRecognitionOverrides = Partial<
  Omit<AdminConfigDto['machineLearning']['facialRecognition'], 'suggestions'> & {
    suggestions: Partial<AdminConfigDto['machineLearning']['facialRecognition']['suggestions']>;
  }
>;

type MachineLearningOverrides = Partial<Pick<AdminConfigDto['machineLearning'], 'petDetection' | 'petRecognition'>>;

const makeMachineLearningConfig = (
  facialRecognitionOverrides: FacialRecognitionOverrides = {},
  machineLearningOverrides: MachineLearningOverrides = {},
): AdminConfigDto =>
  ({
    machineLearning: {
      enabled: true,
      urls: ['http://localhost:3003'],
      availabilityChecks: { enabled: true, interval: 5, timeout: 30 },
      clip: { enabled: true, modelName: 'ViT-B-32__openai', maxDistance: 0.5 },
      duplicateDetection: { enabled: true, maxDistance: 0.01 },
      facialRecognition: {
        enabled: true,
        modelName: 'buffalo_l',
        minScore: 0.7,
        maxDistance: 0.5,
        minFaces: 3,
        ...facialRecognitionOverrides,
        suggestions: {
          enabled: false,
          maxDistance: 0.7,
          ...facialRecognitionOverrides.suggestions,
        },
      },
      ocr: {
        enabled: false,
        modelName: 'PP-OCRv5_mobile',
        minDetectionScore: 0.3,
        minRecognitionScore: 0.5,
        maxResolution: 736,
      },
      petDetection: { enabled: false, modelName: 'yolo11s', minScore: 0.7, ...machineLearningOverrides.petDetection },
      petRecognition: {
        enabled: true,
        modelName: 'pet-recognition-base',
        maxDistance: 0.5,
        minFaces: 2,
        ...machineLearningOverrides.petRecognition,
      },
    },
  }) as unknown as AdminConfigDto;

const mocks = vi.hoisted(() => ({
  featureFlags: { configFile: false, duplicateDetection: true },
  systemConfig: {} as AdminConfigDto,
  defaultSystemConfig: {} as AdminConfigDto,
  // What GET /admin/config/fields reports; a field with `isEditable: false` is locked by the config file or env.
  configFields: [] as AdminConfigFieldDto[],
  saveConfig: vi.fn(),
  showDialog: vi.fn(),
  // Which accordion sections render their body. Mutable so a test that needs to drive a control in
  // another section (e.g. the pet-detection switch) can open it without re-mocking the manager.
  openAccordions: ['facial-recognition', 'pet-recognition'] as string[],
}));

vi.mock(import('#lib/managers/feature-flags-manager.svelte.js'), () => ({
  featureFlagsManager: {
    get value() {
      return mocks.featureFlags;
    },
  } as never,
}));

vi.mock(import('#lib/queries/client.js'), async (importOriginal) => {
  const original = await importOriginal();
  return {
    ...original,
    createPreloadedQuery: ((optionsFn: () => { queryKey: readonly unknown[] }) => ({
      get data() {
        return optionsFn().queryKey.includes('defaults') ? mocks.defaultSystemConfig : mocks.systemConfig;
      },
    })) as never,
    // Only the config fields query is faked; every other query goes to the real client.
    createQuery: ((optionsFn: () => { queryKey: readonly unknown[]; select?: (fields: unknown) => unknown }) => {
      if (!optionsFn().queryKey.includes('fields')) {
        return original.createQuery(optionsFn as never);
      }
      return {
        get data() {
          const { select } = optionsFn();
          return select ? select(mocks.configFields) : mocks.configFields;
        },
      };
    }) as never,
  };
});

vi.mock(import('@tanstack/svelte-query'), async (importOriginal) => ({
  ...(await importOriginal()),
  createMutation: (() => ({ mutate: mocks.saveConfig, isPending: false })) as never,
}));

// SettingAccordion drives open/close through accordionManager (which navigates via goto);
// stub it to keep the facial-recognition section open and avoid SvelteKit navigation in tests.
vi.mock(import('#lib/managers/accordion-manager.svelte.js'), () => ({
  accordionManager: {
    isOpen: (key: string) => mocks.openAccordions.includes(key),
    open: vi.fn(),
    close: vi.fn(),
  } as never,
}));

vi.mock('@immich/ui', async (original) => {
  const mod = await original<typeof import('@immich/ui')>();
  return {
    ...mod,
    modalManager: { showDialog: mocks.showDialog, show: vi.fn() },
  };
});

// SettingInputField sets both `id` and the paired `<label for>` to the raw label string, but it also
// unconditionally sets `aria-labelledby="{label}-label"` on the input — an id this component never
// actually renders anywhere. That pre-existing (unrelated) quirk makes label lookups
// (`getByLabelText`) unreliable for any SettingInputField in this codebase: it prioritizes the dangling
// aria-labelledby over the real for/id association and reports the input as "non-labellable". Read the
// field directly by its (stable, app-assigned) DOM id instead of fighting that helper.
// The id is a dotted i18n key, so it must be matched as a quoted attribute value rather than a
// (dot-sensitive) CSS id selector.
const getSuggestionMaxDistanceInput = () =>
  page
    .getByRole('spinbutton', { name: 'admin.machine_learning_suggestion_max_distance', exact: true })
    .element() as HTMLInputElement;

/** Video pet sampling off, as the server's defaults send it (specs/2026-11-16-video-pet-detection-design.md). */
const petVideo = {
  enabled: false,
  sampleInterval: 2,
  sceneDetection: true,
  maxFrames: 900,
  maxDistance: 0.55,
  minSightings: 2,
};

describe('MachineLearningSettings face suggestions auto-fill', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mocks.featureFlags = { configFile: false, duplicateDetection: true };
    mocks.configFields = [];
    mocks.systemConfig = makeMachineLearningConfig();
    mocks.defaultSystemConfig = makeMachineLearningConfig();
  });

  it('does not rewrite a locked distance, even when the loaded config already violates the invariant', async () => {
    // A value from the config file or an environment variable is validated only against the structural schema on
    // boot, so this combination (suggestions.maxDistance <= facialRecognition.maxDistance) is genuinely reachable.
    mocks.configFields = [
      {
        key: 'machineLearning.facialRecognition.suggestions.maxDistance',
        envName: 'IMMICH_CONFIG_MACHINE_LEARNING_FACIAL_RECOGNITION_SUGGESTIONS_MAX_DISTANCE',
        value: 0.5,
        sources: [{ source: ConfigSource.File, value: 0.5 }],
        isEditable: false,
      },
    ];
    mocks.systemConfig = makeMachineLearningConfig({
      maxDistance: 0.6,
      suggestions: { enabled: true, maxDistance: 0.5 },
    });

    await render(MachineLearningSettings);

    // Give any (incorrectly unguarded) effect a chance to run before asserting it did not fire.
    await vi.waitFor(() => expect(getSuggestionMaxDistanceInput()).toHaveValue(0.5));
  });

  it('auto-fills the distance to recognition distance + 0.2 when enabling with a sub-threshold band', async () => {
    mocks.systemConfig = makeMachineLearningConfig({
      maxDistance: 0.5,
      suggestions: { enabled: false, maxDistance: 0.3 },
    });

    await render(MachineLearningSettings);

    await userEvent.click(
      page.getByRole('switch', { name: 'admin.machine_learning_face_suggestions_setting', exact: true }),
    );

    await vi.waitFor(() => expect(getSuggestionMaxDistanceInput()).toHaveValue(0.7));
  });

  it('leaves the distance untouched when enabling with a value that already exceeds the recognition distance', async () => {
    mocks.systemConfig = makeMachineLearningConfig({
      maxDistance: 0.5,
      suggestions: { enabled: false, maxDistance: 0.9 },
    });

    await render(MachineLearningSettings);

    await userEvent.click(
      page.getByRole('switch', { name: 'admin.machine_learning_face_suggestions_setting', exact: true }),
    );

    await vi.waitFor(() => expect(getSuggestionMaxDistanceInput()).toHaveValue(0.9));
  });

  // S12.14: manually typing a value into the (already-enabled) field and then cycling the
  // suggestions switch off/on must not let the auto-fill effect clobber the admin's choice.
  it('preserves a manually-entered suggestions.maxDistance across a suggestions off/on cycle', async () => {
    mocks.systemConfig = makeMachineLearningConfig({
      maxDistance: 0.5,
      suggestions: { enabled: true, maxDistance: 0.7 },
    });

    await render(MachineLearningSettings);

    const input = getSuggestionMaxDistanceInput();
    await userEvent.clear(input);
    await userEvent.type(input, '0.55');
    await vi.waitFor(() => expect(getSuggestionMaxDistanceInput()).toHaveValue(0.55));

    const suggestionsSwitch = page
      .getByRole('switch', { name: 'admin.machine_learning_face_suggestions_setting', exact: true })
      .element();
    await userEvent.click(suggestionsSwitch);
    await vi.waitFor(() => expect(suggestionsSwitch).not.toBeChecked());
    await userEvent.click(suggestionsSwitch);
    await vi.waitFor(() => expect(suggestionsSwitch).toBeChecked());

    // Positive control in the same body: an unset (invariant-violating) value is still auto-filled
    // on the very same off/on cycle path, so this isn't merely "the effect never runs".
    expect(getSuggestionMaxDistanceInput()).toHaveValue(0.55);
  });

  // "Unset" reaches the form as `undefined` (a partial/legacy config that never wrote this key), not
  // `0` — and `undefined <= maxDistance` is always `false`, so a naive numeric-violation check alone
  // silently skips it. The invariant-violation branch (0.3) is the positive control in the same suite.
  it('auto-fills a genuinely unset (undefined) suggestions.maxDistance on enable', async () => {
    mocks.systemConfig = makeMachineLearningConfig({
      maxDistance: 0.5,
      suggestions: { enabled: false, maxDistance: undefined as unknown as number },
    });

    await render(MachineLearningSettings);

    await userEvent.click(
      page.getByRole('switch', { name: 'admin.machine_learning_face_suggestions_setting', exact: true }),
    );

    await vi.waitFor(() => expect(getSuggestionMaxDistanceInput()).toHaveValue(0.7));
  });

  it('still auto-fills an invariant-violating value across the same off/on cycle', async () => {
    mocks.systemConfig = makeMachineLearningConfig({
      maxDistance: 0.5,
      suggestions: { enabled: true, maxDistance: 0.3 },
    });

    await render(MachineLearningSettings);

    const suggestionsSwitch = page
      .getByRole('switch', { name: 'admin.machine_learning_face_suggestions_setting', exact: true })
      .element();
    await userEvent.click(suggestionsSwitch);
    await vi.waitFor(() => expect(suggestionsSwitch).not.toBeChecked());
    await userEvent.click(suggestionsSwitch);
    await vi.waitFor(() => expect(suggestionsSwitch).toBeChecked());

    await vi.waitFor(() => expect(getSuggestionMaxDistanceInput()).toHaveValue(0.7));
  });
});

describe('MachineLearningSettings suggestions toggle availability', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mocks.featureFlags = { configFile: false, duplicateDetection: true };
    mocks.configFields = [];
    mocks.systemConfig = makeMachineLearningConfig();
    mocks.defaultSystemConfig = makeMachineLearningConfig();
  });

  // S12.13: the server deliberately supports suggestions with the ML master switch off
  // (server/src/utils/misc.ts, pinned by person.service.spec.ts) — the client must not block it.
  it('keeps the suggestions toggle enabled when the ML master switch is off', async () => {
    mocks.systemConfig = makeMachineLearningConfig();
    mocks.systemConfig.machineLearning.enabled = false;

    await render(MachineLearningSettings);

    expect(
      page.getByRole('switch', { name: 'admin.machine_learning_face_suggestions_setting', exact: true }).element(),
    ).not.toBeDisabled();
  });

  it('disables the suggestions toggle when facial recognition itself is off (positive control)', async () => {
    mocks.systemConfig = makeMachineLearningConfig({ enabled: false });

    await render(MachineLearningSettings);

    expect(
      page.getByRole('switch', { name: 'admin.machine_learning_face_suggestions_setting', exact: true }).element(),
    ).toBeDisabled();
  });
});

describe('MachineLearningSettings pet recognition', () => {
  beforeEach(() => {
    vi.clearAllMocks();
    mocks.openAccordions = ['facial-recognition', 'pet-recognition'];
    mocks.featureFlags.configFile = false;
    mocks.systemConfig = makeMachineLearningConfig();
    mocks.defaultSystemConfig = makeMachineLearningConfig();
    mocks.showDialog.mockResolvedValue(true);
  });

  // R8.3: soft-dependency hint under the pet-recognition enable switch.
  describe('detection-dependency hint', () => {
    it('shows a hint when pet detection is disabled', async () => {
      mocks.systemConfig = makeMachineLearningConfig(
        {},
        { petDetection: { enabled: false, modelName: 'yolo11s', minScore: 0.5, video: petVideo } },
      );

      await render(MachineLearningSettings);

      expect(page.getByText('admin.pet_recognition_requires_detection', { exact: true }).element()).toBeInTheDocument();
    });

    it('hides the hint when pet detection is enabled', async () => {
      mocks.systemConfig = makeMachineLearningConfig(
        {},
        { petDetection: { enabled: true, modelName: 'yolo11s', minScore: 0.5, video: petVideo } },
      );

      await render(MachineLearningSettings);

      expect(
        page.getByText('admin.pet_recognition_requires_detection', { exact: true }).query(),
      ).not.toBeInTheDocument();
    });

    // The hint reads the draft (configToEdit), not the saved config: turning detection off and
    // recognition on in one unsaved edit has to warn before the admin presses save, not after.
    it('shows the hint as soon as pet detection is switched off, before saving', async () => {
      mocks.openAccordions = ['facial-recognition', 'pet-recognition', 'pet-detection'];
      mocks.systemConfig = makeMachineLearningConfig(
        {},
        { petDetection: { enabled: true, modelName: 'yolo11s', minScore: 0.5, video: petVideo } },
      );

      await render(MachineLearningSettings);

      expect(
        page.getByText('admin.pet_recognition_requires_detection', { exact: true }).query(),
      ).not.toBeInTheDocument();

      await userEvent.click(
        page.getByRole('switch', { name: 'admin.machine_learning_pet_detection_setting', exact: true }),
      );

      await vi.waitFor(() =>
        expect(
          page.getByText('admin.pet_recognition_requires_detection', { exact: true }).element(),
        ).toBeInTheDocument(),
      );
      expect(mocks.saveConfig).not.toHaveBeenCalled();
    });
  });

  // R8.4: model-change confirm — pairs with the server-side scoped-purge switch (Slice 5).
  describe('model-change confirm', () => {
    it('opens a confirm dialog when the model changed, and blocks the save on cancel', async () => {
      mocks.showDialog.mockResolvedValue(false);
      await render(MachineLearningSettings);

      const select = page
        .getByLabelText('admin.machine_learning_pet_recognition_model', { exact: true })
        .element() as HTMLSelectElement;
      await userEvent.selectOptions(select, 'pet-recognition-large');

      await userEvent.click(page.getByRole('button', { name: 'save', exact: true }));

      await vi.waitFor(() => {
        expect(mocks.showDialog).toHaveBeenCalledWith({ prompt: 'admin.pet_recognition_model_change_warning' });
      });
      expect(mocks.saveConfig).not.toHaveBeenCalled();
    });

    it('proceeds with the save once the model-change confirm is accepted', async () => {
      mocks.showDialog.mockResolvedValue(true);
      await render(MachineLearningSettings);

      const select = page
        .getByLabelText('admin.machine_learning_pet_recognition_model', { exact: true })
        .element() as HTMLSelectElement;
      await userEvent.selectOptions(select, 'pet-recognition-large');

      await userEvent.click(page.getByRole('button', { name: 'save', exact: true }));

      await vi.waitFor(() => {
        expect(mocks.saveConfig).toHaveBeenCalled();
      });
    });

    it('does not open the confirm dialog when the model is unchanged', async () => {
      await render(MachineLearningSettings);

      await userEvent.click(page.getByRole('button', { name: 'save', exact: true }));

      await vi.waitFor(() => {
        expect(mocks.saveConfig).toHaveBeenCalled();
      });
      expect(mocks.showDialog).not.toHaveBeenCalled();
    });
  });
});
