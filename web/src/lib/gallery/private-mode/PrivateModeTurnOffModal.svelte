<script lang="ts">
  import { PrivateModeReleaseTarget } from '@immich/sdk';
  import { Button, Modal, ModalBody, ModalFooter, Stack, Text } from '@immich/ui';
  import { mdiShieldLockOutline } from '@mdi/js';
  import { t } from 'svelte-i18n';

  /**
  Turning private mode off while photos are private: it is refused until none is, so the user picks what happens to
  them first. Resolves the release target, or nothing on cancel.
  */
  type Props = {
    count: number;
    onClose: (target?: PrivateModeReleaseTarget) => void;
  };

  let { count, onClose }: Props = $props();
</script>

<Modal title={$t('private_mode_turn_off_title')} icon={mdiShieldLockOutline} size="small" onClose={() => onClose()}>
  <ModalBody>
    <Text size="small">{$t('private_mode_turn_off_prompt', { values: { count } })}</Text>
  </ModalBody>
  <ModalFooter>
    <Stack gap={2} class="w-full">
      <Button shape="round" fullWidth onclick={() => onClose(PrivateModeReleaseTarget.Ordinary)}>
        {$t('private_mode_release_ordinary', { values: { count } })}
      </Button>
      <Button shape="round" fullWidth color="secondary" onclick={() => onClose(PrivateModeReleaseTarget.Locked)}>
        {$t('private_mode_release_locked', { values: { count } })}
      </Button>
      <Button shape="round" fullWidth color="secondary" variant="ghost" onclick={() => onClose()}>
        {$t('cancel')}
      </Button>
    </Stack>
  </ModalFooter>
</Modal>
