<script lang="ts">
  import SpacePersonPicker from '#lib/gallery/asset-viewer/SpacePersonPicker.svelte';
  import { moveSpacePersonFaces } from '#lib/gallery/people/move-space-person-faces.ts';
  import { handleError } from '#lib/utils/handle-error.ts';
  import { modalManager, shortcut, toastManager } from '@immich/ui';
  import { t } from 'svelte-i18n';

  /**
  "Fix incorrect match" on a space person's page, for editors of the space. The owner's `UnmergeFaceSelector` lists and
  writes their own people, so this uses the space's picker, the one for a single face in the viewer.
  */
  type Props = {
    spaceId: string;
    personId: string;
    assetIds: string[];
    /** The photos that no longer show the person. */
    onMoved: (assetIds: string[]) => void;
    onClose: () => void;
  };

  const { spaceId, personId, assetIds, onMoved, onClose }: Props = $props();

  // Also while the question is open, so Escape answers that and leaves the panel.
  let isSaving = $state(false);

  const move = async (to: { id: string; name: string } | { name: string }) => {
    const ids = [...assetIds];
    const name = to.name || null;
    isSaving = true;
    try {
      const isConfirmed = await modalManager.showDialog({
        title: $t('fix_incorrect_match'),
        prompt: $t('fix_incorrect_match_prompt', { values: { count: ids.length, name } }),
        confirmText: $t('reassign'),
        confirmColor: 'primary',
      });
      if (!isConfirmed) {
        return;
      }

      const { movedIds, error } = await moveSpacePersonFaces({ spaceId, personId, assetIds: ids, to });
      const values = { moved: movedIds.length, total: ids.length };
      if (movedIds.length === ids.length) {
        toastManager.success($t('reassigned_assets_to_existing_person', { values: { count: ids.length, name } }));
      } else if (error) {
        const message = $t('fix_incorrect_match_partial', { values });
        handleError(error, message, { notify: false });
        toastManager.danger(message);
      } else {
        toastManager.warning($t('fix_incorrect_match_not_found', { values }));
      }
      onMoved(movedIds);
      onClose();
    } catch (error) {
      handleError(error, $t('errors.unable_to_reassign_assets_new_person'));
    } finally {
      isSaving = false;
    }
  };

  const close = () => {
    if (!isSaving) {
      onClose();
    }
  };
</script>

<svelte:document {@attach shortcut({ shortcut: { key: 'Escape' }, onShortcut: close })} />

<aside class="fixed inset-y-0 inset-e-0 z-10 w-90 max-w-full border-s border-subtle" aria-busy={isSaving}>
  <SpacePersonPicker
    {spaceId}
    title={$t('fix_incorrect_match')}
    excludePersonId={personId}
    {isSaving}
    onSelect={(person) => void move(person)}
    onCreate={(name) => void move({ name })}
    onClose={close}
  />
</aside>
