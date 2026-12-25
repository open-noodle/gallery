<script lang="ts">
  import { cropTools } from '#lib/gallery/edit/crop-tools.svelte.ts';
  import { imageAdjustManager, type AdjustStep } from '#lib/gallery/edit/image-adjust-manager.svelte.ts';
  import { ADJUST_VALUES, type AdjustValue } from '#lib/gallery/edit/image-adjust.ts';
  import { aperture } from '#lib/gallery/edit/portrait.ts';
  import { t } from 'svelte-i18n';

  /** The changes since the editor was opened, newest first. Choosing one goes back to it. */
  const steps = $derived([...imageAdjustManager.steps.entries()].map(([index, step]) => ({ step, index })).reverse());

  const isValue = (control: string): control is AdjustValue => Object.hasOwn(ADJUST_VALUES, control);
  const signed = (value: number) => (value > 0 ? `+${value}` : String(value));

  const nameOf = ({ control, look, mark }: AdjustStep) => {
    switch (control) {
      case 'markup': {
        return $t(`editor_markup_${mark!}`);
      }
      case 'look': {
        return $t(`editor_look_${look!}`);
      }
      case 'opened': {
        return $t('editor_history_opened');
      }
      case 'auto': {
        return $t('editor_auto');
      }
      case 'reset': {
        return $t('reset');
      }
      default: {
        return $t(`editor_adjust_${control}`);
      }
    }
  };
  const amountOf = ({ control, strength, state }: AdjustStep) => {
    if (strength !== undefined) {
      return `${strength}%`;
    }
    if (control === 'straighten') {
      return `${signed(cropTools.toShown(state.straighten))}°`;
    }
    if (control === 'blur') {
      return state.blur === 0 ? '0' : aperture(state.blur);
    }
    if (control === 'light') {
      return $t(`editor_portrait_${state.light}`);
    }
    if (control === 'lightStrength') {
      return `${state.lightStrength}%`;
    }
    if (control === 'backdrop' || control === 'focus') {
      return signed(state[control]);
    }
    return isValue(control) ? signed(state[control]) : '';
  };
</script>

<section aria-labelledby="adjust-steps">
  <h3 id="adjust-steps" class="mb-2 text-sm">{$t('editor_history')}</h3>
  <ol class="flex max-h-60 flex-col overflow-y-auto text-sm" data-testid="adjust-steps">
    {#each steps as { step, index } (index)}
      <li>
        <button
          type="button"
          class={[
            'flex w-full items-center justify-between rounded-lg px-3 py-1.5 text-start hover:bg-white/10',
            index === imageAdjustManager.position && 'bg-white/10 font-medium',
            index > imageAdjustManager.position && 'opacity-40',
          ]}
          aria-current={index === imageAdjustManager.position ? 'step' : undefined}
          onclick={() => imageAdjustManager.jumpTo(index)}
        >
          <span>{nameOf(step)}</span>
          <span class="tabular-nums opacity-70">{amountOf(step)}</span>
        </button>
      </li>
    {/each}
  </ol>
</section>
