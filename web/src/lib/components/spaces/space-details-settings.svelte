<script lang="ts">
  import ColorPicker from '#lib/components/spaces/color-picker.svelte';
  import { updateSpaceDetails } from '#lib/services/space.service.ts';
  import { UserAvatarColor, type SharedSpaceResponseDto } from '@immich/sdk';
  import { Button, Field, Input, Label, Textarea } from '@immich/ui';
  import { t } from 'svelte-i18n';
  import { invalidateAll } from '$app/navigation';

  // The Space's name, description and color, in the Settings tab (owners and editors).
  type Props = {
    space: SharedSpaceResponseDto;
  };

  let { space }: Props = $props();

  // The saved values: Save stays off until the form differs from them, and they follow a save.
  const savedDescription = $derived(space.description ?? '');
  const savedColor = $derived(space.color ?? UserAvatarColor.Primary);

  let name = $state(space.name);
  let description = $state(space.description ?? '');
  let color = $state<UserAvatarColor>(space.color ?? UserAvatarColor.Primary);
  let isSubmitting = $state(false);

  const changed = $derived(name.trim() !== space.name || description !== savedDescription || color !== savedColor);

  const onSubmit = async (event: SubmitEvent) => {
    event.preventDefault();
    try {
      isSubmitting = true;

      // Only send `description` when it actually changed. A space created without one stores
      // `null` server-side; always sending '' would clobber it on a pure rename. When the user
      // DOES change it (including clearing it to ''), send that verbatim — '' clears it
      // server-side, whereas omitting the key (or `undefined`) would leave the old value.
      const success = await updateSpaceDetails(space.id, {
        name: name.trim(),
        ...(description !== savedDescription && { description }),
        color,
      });
      if (success) {
        name = name.trim();
        await invalidateAll();
      }
    } finally {
      isSubmitting = false;
    }
  };
</script>

<form class="flex flex-col gap-4" onsubmit={onSubmit} data-testid="space-details-settings">
  <Field label={$t('name')} required>
    <Input bind:value={name} maxlength={100} disabled={isSubmitting} data-testid="space-edit-name" />
  </Field>
  <Field label={$t('description')}>
    <Textarea bind:value={description} maxlength={500} disabled={isSubmitting} data-testid="space-edit-description" />
  </Field>
  <!-- A Field's label is drawn by its input; the color picker has none, so it gets its own. -->
  <div class="flex flex-col gap-1" role="group" aria-labelledby="space-color-label">
    <Label id="space-color-label" label={$t('color')} size="small" />
    <ColorPicker value={color} onchange={(c) => (color = c)} />
  </div>
  <div class="flex justify-end">
    <Button
      shape="round"
      type="submit"
      size="small"
      disabled={!changed || name.trim().length === 0 || isSubmitting}
      data-testid="space-details-save"
    >
      {$t('save')}
    </Button>
  </div>
</form>
