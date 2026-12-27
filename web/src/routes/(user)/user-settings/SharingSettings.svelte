<!--
  Option M: Gallery does not ship upstream's cluster-groups feature — cross-user recognition is
  answered by shared spaces + face_identity, and ClusterGroupController is deliberately not
  mounted (see server/src/controllers/index.ts). Upstream's cluster-group half of this settings
  page is therefore removed; what remains is the partner sharing that PartnerSettings.svelte used
  to own before #30739 merged the two.
-->
<script lang="ts">
  import PartnerCard from '#lib/gallery/partners/PartnerCard.svelte';
  import PartnerSelectionModal from '#lib/modals/PartnerSelectionModal.svelte';
  import { createQuery, executeMutation } from '#lib/queries/client.ts';
  import {
    createPartnerMutation,
    getPartnersQuery,
    removePartnerMutation,
    updatePartnerMutation,
  } from '#lib/queries/partner.query.ts';
  import { getServerErrorMessage } from '#lib/utils/handle-error.ts';
  import { PartnerDirection, type PartnerResponseDto } from '@immich/sdk';
  import { Button, Text, modalManager } from '@immich/ui';
  import { sortBy } from 'lodash-es';
  import { t } from 'svelte-i18n';

  type PartnerSharing = {
    user: PartnerResponseDto;
    sharedByMe: boolean;
    sharedWithMe: boolean;
  };

  const queries = {
    sharedBy: createQuery(() => getPartnersQuery(PartnerDirection.SharedBy)),
    sharedWith: createQuery(() => getPartnersQuery(PartnerDirection.SharedWith)),
  };

  const partners = $derived.by(() => {
    const partners: Record<string, PartnerSharing> = {};
    for (const user of queries.sharedBy.data ?? []) {
      partners[user.id] = { user, sharedByMe: true, sharedWithMe: false };
    }
    for (const user of queries.sharedWith.data ?? []) {
      partners[user.id] = { user, sharedByMe: Object.hasOwn(partners, user.id), sharedWithMe: true };
    }
    // By name, so a card keeps its place when one direction changes.
    return sortBy(Object.values(partners), ({ user }) => (user.name ?? user.email).toLowerCase());
  });

  // A card describes both directions, so neither may be guessed before its query has answered.
  // Read both queries every time: a query only reports changes to fields that were read before.
  const isLoaded = $derived([queries.sharedBy.data, queries.sharedWith.data].every(Boolean));
  const error = $derived([queries.sharedBy.error, queries.sharedWith.error].find(Boolean));

  const handleRemovePartner = (partner: PartnerResponseDto) =>
    executeMutation(removePartnerMutation, [{ id: partner.id }], {
      confirm: {
        title: $t('stop_photo_sharing'),
        prompt: $t('stop_photo_sharing_description', { values: { partner: partner.name ?? partner.email } }),
      },
    });

  const handleCreatePartners = async () => {
    const users = await modalManager.show(PartnerSelectionModal, {
      excludedUserIds: partners.map(({ user }) => user.id),
    });

    for (const user of users ?? []) {
      await executeMutation(createPartnerMutation, [{ partnerCreateDto: { sharedWithId: user.id } }]);
    }
  };

  const handleShareBack = (partner: PartnerResponseDto) =>
    executeMutation(createPartnerMutation, [{ partnerCreateDto: { sharedWithId: partner.id } }]);

  const handleShowOnTimelineChanged = (partner: PartnerSharing, inTimeline: boolean) =>
    executeMutation(updatePartnerMutation, [{ id: partner.user.id, partnerUpdateDto: { inTimeline } }]);
</script>

<section class="my-4">
  <Text size="large" fontWeight="medium">{$t('partners')}</Text>

  {#if isLoaded}
    {#each partners as partner (partner.user.id)}
      <PartnerCard
        {...partner}
        onShareBack={() => handleShareBack(partner.user)}
        onStopSharing={() => handleRemovePartner(partner.user)}
        onShowInTimeline={(inTimeline) => handleShowOnTimelineChanged(partner, inTimeline)}
      />
    {:else}
      <Text class="mt-4" size="small" color="muted">{$t('partner_page_empty_message')}</Text>
    {/each}
  {:else if error}
    <Text class="mt-4" size="small" color="danger">
      {$t('error_loading_partners', { values: { error: getServerErrorMessage(error) ?? error.message } })}
    </Text>
  {/if}

  <div class="mt-5 flex justify-end">
    <Button shape="round" size="small" onclick={() => handleCreatePartners()}>{$t('add_partner')}</Button>
  </div>
</section>
