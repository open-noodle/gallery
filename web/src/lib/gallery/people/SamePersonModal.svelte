<script lang="ts">
  import ImageThumbnail from '#lib/components/assets/thumbnail/ImageThumbnail.svelte';
  import { Button, HStack, Icon, Modal, ModalBody, ModalFooter } from '@immich/ui';
  import { mdiCallMerge } from '@mdi/js';
  import { t } from 'svelte-i18n';

  /**
  Asks whether a face or an unnamed person is somebody who already has the name just typed. "No" and closing the
  question are different answers: with "no" the name is for somebody else and is saved, closing it saves nothing.
  */
  type Props = {
    name: string;
    /** The face or person being named. */
    thumbnailUrl: string;
    /** The person who has the name. */
    namesakeThumbnailUrl: string;
    /** Whether "yes" merges two people, rather than giving one face to a person. */
    isMerge: boolean;
    onClose: (isSamePerson?: boolean) => void;
  };

  const { name, thumbnailUrl, namesakeThumbnailUrl, isMerge, onClose }: Props = $props();
</script>

<Modal
  title={isMerge ? `${$t('merge_people')} - ${name}` : name}
  size="small"
  onClose={() => onClose()}
  onOpenAutoFocus={(event) => {
    event.preventDefault();
    document.querySelector<HTMLElement>('#same-person-yes')?.focus();
  }}
>
  <ModalBody>
    <div class="flex items-center justify-center gap-4 py-4">
      <div class="size-24">
        <ImageThumbnail circle shadow url={thumbnailUrl} altText="" widthStyle="100%" />
      </div>
      <Icon icon={mdiCallMerge} size="48" class="rotate-90" aria-hidden />
      <div class="size-24">
        <ImageThumbnail circle shadow url={namesakeThumbnailUrl} altText={name} widthStyle="100%" />
      </div>
    </div>
    <p class="text-xl">{$t('are_these_the_same_person')}</p>
    {#if isMerge}
      <p class="pt-2 text-sm">{$t('they_will_be_merged_together')}</p>
    {/if}
  </ModalBody>
  <ModalFooter>
    <HStack fullWidth>
      <Button shape="round" color="secondary" fullWidth onclick={() => onClose(false)}>{$t('no')}</Button>
      <Button id="same-person-yes" shape="round" fullWidth onclick={() => onClose(true)}>{$t('yes')}</Button>
    </HStack>
  </ModalFooter>
</Modal>
