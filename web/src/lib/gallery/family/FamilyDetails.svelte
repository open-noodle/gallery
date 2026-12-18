<script lang="ts">
  import { Route } from '#lib/route.ts';
  import {
    FamilyOperationType as Op,
    Type,
    type FamilyOperationDto,
    type FamilyParentKind,
    type FamilyPartnershipResponseDto,
  } from '@immich/sdk';
  import { Button, Checkbox, Field, HelperText, IconButton, Input, Label, Textarea } from '@immich/ui';
  import {
    mdiClose,
    mdiImageMultipleOutline,
    mdiLinkVariant,
    mdiLinkVariantOff,
    mdiOpenInNew,
    mdiTrashCanOutline,
  } from '@mdi/js';
  import { t, type Translations } from 'svelte-i18n';
  import { goto } from '$app/navigation';
  import FamilyPortrait from './FamilyPortrait.svelte';
  import { lifespan, parseFamilyDate } from './dates.ts';
  import type { FamilyTreeManager } from './family-tree-manager.svelte.ts';
  import {
    childrenOf,
    extraParentsOf,
    firstName,
    mainParentsOf,
    otherPartner,
    parentsOf,
    partnershipsOf,
    yearOf,
  } from './graph.ts';
  import { getMemberPictureUrl } from './urls.ts';

  type Props = {
    manager: FamilyTreeManager;
    onGo: (id: string) => void;
    onApply: (operations: FamilyOperationDto[], message?: string) => Promise<boolean>;
    onRemove: (id: string) => void;
    onPartnership: (edge: FamilyPartnershipResponseDto) => void;
    onLinkPhoto: (id: string) => void;
    onSetMe: (id: string) => void;
    onPortrait: (id: string, file: File) => void;
    onRemovePortrait: (id: string) => void;
    onClose: () => void;
  };
  let {
    manager,
    onGo,
    onApply,
    onRemove,
    onPartnership,
    onLinkPhoto,
    onSetMe,
    onPortrait,
    onRemovePortrait,
    onClose,
  }: Props = $props();

  const member = $derived(manager.selected!);
  const id = $derived(member.id);
  /** The graph lends an unnamed person the name of who they are linked to; this is what the tree itself has. */
  const storedName = $derived(manager.tree.members.find((item) => item.id === id)?.name ?? '');
  const graph = $derived(manager.graph);
  const canEdit = $derived(manager.canEdit);
  const nameOf = (other: string) => {
    const person = graph.members.get(other);
    return person?.isPlaceholder ? $t('family_unknown') : person?.name || $t('family_unnamed');
  };
  const short = (other: string) => firstName(graph.members.get(other)?.name ?? '') || nameOf(other);
  const years = $derived(lifespan(member));
  const parents = $derived(parentsOf(graph, id));
  const partnerships = $derived(partnershipsOf(graph, id));
  const children = $derived(childrenOf(graph, id));
  const otherMe = $derived(manager.meId !== undefined && manager.meId !== id);

  let bornError = $state(false);
  let diedError = $state(false);
  let fileInput = $state<HTMLInputElement>();
  const KINDS = ['birth', 'adoptive', 'foster', 'step', 'guardian'] as const;

  const update = (facts: Partial<FamilyOperationDto>) =>
    onApply([{ type: Op.PersonUpdate, memberId: id, version: member.version, ...facts }]);
  const valueOf = (event: Event) => (event.currentTarget as HTMLInputElement).value;

  const saveName = (event: Event) => {
    const name = valueOf(event).trim();
    if (name !== storedName) {
      void update({ name });
    }
  };
  const saveDate = (field: 'born' | 'died', event: Event) => {
    const date = parseFamilyDate(valueOf(event));
    if (field === 'born') {
      bornError = date === undefined;
    } else {
      diedError = date === undefined;
    }
    if (date !== undefined && date !== member[field]) {
      void update({ [field]: date });
    }
  };
  const saveNotes = (event: Event) => {
    const notes = (event.currentTarget as HTMLTextAreaElement).value;
    if (notes !== member.notes) {
      void update({ notes });
    }
  };

  const versionOf = (childId: string, parentId: string) =>
    parentsOf(graph, childId).find((edge) => edge.parentId === parentId)?.version;
  const removeParent = (childId: string, parentId: string) =>
    onApply(
      [{ type: Op.ParentRemove, memberId: childId, otherMemberId: parentId, version: versionOf(childId, parentId) }],
      $t('family_parent_removed', { values: { parent: short(parentId), child: short(childId) } }),
    );
  const setKind = (parentId: string, kind: string) =>
    onApply([
      {
        type: Op.ParentUpdate,
        memberId: id,
        otherMemberId: parentId,
        version: versionOf(id, parentId),
        kind: (kind || null) as FamilyParentKind | null,
      },
    ]);
  const drawUnder = (parentId: string) => {
    const main = mainParentsOf(graph, id);
    const isWith = (other: string) =>
      partnershipsOf(graph, other).some((edge) => otherPartner(edge, other) === parentId);
    const keep = main.find((other) => isWith(other)) ?? main[0];
    return onApply([
      {
        type: Op.MainParentsSet,
        memberId: id,
        parentIds: [...(keep ? [keep] : []), parentId],
        expectedParentIds: main,
        keepReplaced: true,
      },
    ]);
  };
  const partnerText = (edge: (typeof partnerships)[number]) => {
    const from = yearOf(edge.startDate);
    const to = yearOf(edge.endDate);
    const status = $t(`family_status_${edge.status}`);
    if (from !== undefined && to !== undefined) {
      return $t('family_partner_from_to', { values: { status, from: String(from), to: String(to) } });
    }
    return from === undefined ? status : $t('family_partner_since', { values: { status, from: String(from) } });
  };
  const onFile = (event: Event) => {
    const input = event.currentTarget as HTMLInputElement;
    const file = input.files?.[0];
    if (file) {
      onPortrait(id, file);
    }
    input.value = '';
  };
  const seePhotos = () => {
    const profile = member.profile!;
    void goto(
      profile.type === Type.SpacePerson && profile.spaceId
        ? Route.viewSpacePerson(profile.spaceId, profile.id)
        : Route.viewPerson({ id: profile.id }),
    );
  };
</script>

{#snippet removeButton(label: string, onclick: () => void)}
  {#if canEdit}
    <IconButton
      icon={mdiLinkVariantOff}
      size="small"
      shape="round"
      variant="ghost"
      color="secondary"
      aria-label={label}
      class="opacity-60 transition-opacity group-focus-within:opacity-100 group-hover:opacity-100"
      {onclick}
    />
  {/if}
{/snippet}

{#snippet relative(other: string, text: string, onremove: () => void)}
  {const person = $derived(graph.members.get(other)!)}
  <div class="group flex items-center gap-1">
    <button
      type="button"
      class="flex min-w-0 flex-1 items-center gap-3 rounded-xl p-2 text-start hover:bg-subtle"
      onclick={() => onGo(other)}
    >
      <FamilyPortrait
        name={person.name}
        url={getMemberPictureUrl(manager.tree.id, person)}
        isPlaceholder={person.isPlaceholder}
      />
      <span class="min-w-0">
        <span class="block truncate text-sm font-medium">{nameOf(other)}</span>
        <span class="block text-xs text-gray-500 dark:text-gray-400">{text}</span>
      </span>
    </button>
    {@render removeButton($t('family_remove_link_to', { values: { name: nameOf(other) } }), onremove)}
  </div>
{/snippet}

<aside
  class="relative w-90 shrink-0 immich-scrollbar overflow-y-auto border-s border-gray-200 bg-light p-2 text-dark max-md:absolute max-md:inset-x-0 max-md:bottom-0 max-md:z-30 max-md:h-3/5 max-md:w-full max-md:rounded-t-2xl max-md:border-s-0 max-md:border-t max-md:shadow-lg dark:border-gray-800"
  aria-label={$t('details')}
  data-testid="family-details"
>
  <div class="flex items-center gap-2">
    <IconButton
      icon={mdiClose}
      aria-label={$t('close')}
      shape="round"
      variant="ghost"
      color="secondary"
      onclick={onClose}
    />
    <p class="text-lg">{$t('details')}</p>
  </div>

  {#key id}
    <div class="flex flex-col gap-5 p-4">
      <div class="flex items-center gap-4">
        <FamilyPortrait
          name={member.name}
          url={getMemberPictureUrl(manager.tree.id, member)}
          isPlaceholder={member.isPlaceholder}
          isDeceased={member.isDeceased || !!member.died}
          class="size-20 text-2xl"
        />
        <div class="min-w-0">
          <p class="text-xl/tight font-semibold tracking-tight wrap-break-word">{nameOf(id)}</p>
          <p class="text-sm text-gray-500 dark:text-gray-400">
            {$t(years.key as Translations, { values: years.values })}
          </p>
        </div>
      </div>

      {#if canEdit}
        <div class="flex flex-col gap-3">
          <Field label={$t('name')}>
            <Input
              size="small"
              value={storedName}
              maxlength={200}
              placeholder={member.name || $t('family_add_a_name')}
              onchange={saveName}
            />
          </Field>
          {#if storedName === '' && member.name !== ''}
            <div class="-mt-1 text-sm text-gray-500 dark:text-gray-400">
              {$t('family_name_from_photos')}
              <Button
                variant="ghost"
                size="small"
                shape="round"
                class="-ms-3"
                onclick={() => void update({ name: member.name })}
              >
                {$t('family_use_name', { values: { name: member.name } })}
              </Button>
            </div>
          {/if}
          <div class="grid grid-cols-2 gap-3">
            <div>
              <Field label={$t('family_born')} invalid={bornError}>
                <Input
                  size="small"
                  value={member.born ?? ''}
                  placeholder={$t('family_date_placeholder')}
                  onchange={(event: Event) => saveDate('born', event)}
                />
              </Field>
              <div class="mt-1.5 flex items-center gap-2">
                <Checkbox
                  id="born-approx"
                  size="tiny"
                  checked={member.bornApprox}
                  onCheckedChange={(checked) => void update({ bornApprox: checked })}
                />
                <Label for="born-approx" size="tiny" label={$t('family_about')} />
              </div>
            </div>
            <div>
              <Field label={$t('family_died')} invalid={diedError}>
                <Input
                  size="small"
                  value={member.died ?? ''}
                  placeholder={member.isDeceased ? $t('family_date_unknown') : $t('family_living')}
                  onchange={(event: Event) => saveDate('died', event)}
                />
              </Field>
              <div class="mt-1.5 flex items-center gap-2">
                <Checkbox
                  id="died-approx"
                  size="tiny"
                  checked={member.diedApprox}
                  onCheckedChange={(checked) => void update({ diedApprox: checked })}
                />
                <Label for="died-approx" size="tiny" label={$t('family_about')} />
              </div>
            </div>
          </div>
          {#if bornError || diedError}
            <HelperText color="danger">{$t('family_date_invalid')}</HelperText>
          {/if}
          {#if !member.died}
            <div class="flex items-center gap-2">
              <Checkbox
                id="deceased"
                size="tiny"
                checked={member.isDeceased}
                onCheckedChange={(checked) => void update({ isDeceased: checked })}
              />
              <Label for="deceased" size="tiny" label={$t('family_has_died')} />
            </div>
          {/if}
        </div>
      {/if}

      {#if member.isPlaceholder}
        {#if canEdit}
          <p class="rounded-2xl bg-gray-100 p-4 text-sm dark:bg-gray-900">{$t('family_placeholder_help')}</p>
        {/if}
      {:else if member.profile}
        <div class="rounded-2xl bg-gray-100 p-4 dark:bg-gray-900">
          <p class="text-sm">{$t('family_linked_in_people')}</p>
          <div class="-ms-2 mt-1 flex flex-wrap">
            <Button size="tiny" shape="round" variant="ghost" leadingIcon={mdiImageMultipleOutline} onclick={seePhotos}>
              {$t('family_see_photos')}
            </Button>
            {#if canEdit}
              <Button
                size="tiny"
                shape="round"
                variant="ghost"
                color="secondary"
                onclick={() =>
                  void onApply(
                    [{ type: Op.PhotoUnlink, memberId: id, version: member.version }],
                    $t('family_photo_unlinked', { values: { name: short(id) } }),
                  )}
              >
                {$t('family_unlink')}
              </Button>
            {/if}
            {#if !member.isMe}
              <Button size="tiny" shape="round" variant="ghost" color="secondary" onclick={() => onSetMe(id)}>
                {otherMe ? $t('family_this_is_me_instead') : $t('family_this_is_me')}
              </Button>
            {/if}
          </div>
          {#if member.sameAs && member.sameAs.length > 0}
            <p class="mt-2 text-xs text-gray-500 dark:text-gray-400">
              {$t('family_also_linked_to', {
                values: { names: member.sameAs.map((other) => nameOf(other)).join(', ') },
              })}
            </p>
          {/if}
        </div>
      {:else if canEdit}
        <div class="rounded-2xl bg-gray-100 p-4 dark:bg-gray-900">
          <p class="text-sm">
            {member.hasHiddenLink ? $t('family_linked_hidden') : $t('family_not_linked')}
          </p>
          <div class="-ms-2 mt-1 flex">
            <Button
              size="tiny"
              shape="round"
              variant="ghost"
              leadingIcon={mdiLinkVariant}
              onclick={() => onLinkPhoto(id)}
            >
              {$t('family_link_person')}
            </Button>
            {#if member.hasHiddenLink}
              <Button
                size="tiny"
                shape="round"
                variant="ghost"
                color="secondary"
                onclick={() => void onApply([{ type: Op.PhotoUnlink, memberId: id, version: member.version }])}
              >
                {$t('family_unlink')}
              </Button>
            {/if}
          </div>
        </div>
      {/if}

      {#if canEdit && !member.isPlaceholder}
        <div class="-ms-3 -mt-3 flex">
          <input bind:this={fileInput} type="file" accept="image/*" class="hidden" onchange={onFile} />
          <Button size="tiny" shape="round" variant="ghost" color="secondary" onclick={() => fileInput?.click()}>
            {member.portraitVersion ? $t('family_replace_portrait') : $t('family_add_portrait')}
          </Button>
          {#if member.portraitVersion}
            <Button size="tiny" shape="round" variant="ghost" color="secondary" onclick={() => onRemovePortrait(id)}>
              {$t('family_remove_portrait')}
            </Button>
          {/if}
        </div>
      {/if}

      {#if parents.length + partnerships.length + children.length > 0}
        <div>
          <h2 class="mb-1 text-sm font-medium text-gray-500 dark:text-gray-400">{$t('family_heading')}</h2>
          <div class="-mx-2">
            {#each parents as edge (edge.parentId)}
              {const person = $derived(graph.members.get(edge.parentId)!)}
              <div class="group flex items-center gap-1 rounded-xl hover:bg-subtle">
                <button
                  type="button"
                  class="shrink-0 rounded-xl p-2"
                  aria-label={$t('family_go_to', { values: { name: nameOf(edge.parentId) } })}
                  onclick={() => onGo(edge.parentId)}
                >
                  <FamilyPortrait
                    name={person.name}
                    url={getMemberPictureUrl(manager.tree.id, person)}
                    isPlaceholder={person.isPlaceholder}
                  />
                </button>
                <span class="min-w-0 flex-1 ps-1">
                  <button
                    type="button"
                    class="block max-w-full truncate text-sm font-medium"
                    onclick={() => onGo(edge.parentId)}
                  >
                    {nameOf(edge.parentId)}
                  </button>
                  {#if canEdit}
                    <select
                      class="rounded-lg border-none bg-transparent py-0.5 ps-0 pe-1 text-xs text-gray-500 hover:text-primary dark:text-gray-400"
                      aria-label={$t('family_parent_kind_of', { values: { name: nameOf(edge.parentId) } })}
                      value={edge.kind ?? ''}
                      onchange={(event) => void setKind(edge.parentId, event.currentTarget.value)}
                    >
                      <option value="">{$t('family_parent')}</option>
                      {#each KINDS as kind (kind)}
                        <option value={kind}>{$t(`family_parent_${kind}`)}</option>
                      {/each}
                    </select>
                  {:else}
                    <span class="block text-xs text-gray-500 dark:text-gray-400">
                      {edge.kind ? $t(`family_parent_${edge.kind}`) : $t('family_parent')}
                    </span>
                  {/if}
                </span>
                {#if canEdit && extraParentsOf(graph, id).some((extra) => extra.parentId === edge.parentId)}
                  <Button
                    size="tiny"
                    shape="round"
                    variant="ghost"
                    color="secondary"
                    class="whitespace-nowrap"
                    onclick={() => void drawUnder(edge.parentId)}
                  >
                    {$t('family_draw_under')}
                  </Button>
                {/if}
                {@render removeButton(
                  $t('family_remove_link_to', { values: { name: nameOf(edge.parentId) } }),
                  () => void removeParent(id, edge.parentId),
                )}
              </div>
            {/each}
            {#each partnerships as edge (edge.id)}
              {const other = $derived(otherPartner(edge, id))}
              {@render relative(
                other,
                partnerText(edge),
                () =>
                  void onApply(
                    [{ type: Op.PartnershipRemove, partnershipId: edge.id, version: edge.version }],
                    $t('family_partnership_removed', { values: { one: short(id), two: short(other) } }),
                  ),
              )}
              {#if canEdit}
                <Button
                  class="ms-9 self-start"
                  variant="ghost"
                  color="secondary"
                  size="tiny"
                  shape="round"
                  onclick={() => onPartnership(edge)}
                >
                  {$t('family_edit_partnership')}
                </Button>
              {/if}
            {/each}
            {#each children as edge (edge.childId)}
              {@render relative(
                edge.childId,
                edge.kind ? $t(`family_child_${edge.kind}`) : $t('family_child'),
                () => void removeParent(edge.childId, id),
              )}
            {/each}
          </div>
        </div>
      {/if}

      {#if canEdit && !member.isPlaceholder}
        <Field label={$t('notes')}>
          <Textarea size="small" value={member.notes} maxlength={10_000} grow onchange={saveNotes} />
        </Field>
      {:else if member.notes}
        <div>
          <h2 class="mb-1 text-sm font-medium text-gray-500 dark:text-gray-400">{$t('notes')}</h2>
          <p class="text-sm whitespace-pre-wrap">{member.notes}</p>
        </div>
      {/if}

      {#each member.syncs ?? [] as sync (sync.id)}
        <div class="rounded-2xl bg-gray-100 p-4 dark:bg-gray-900">
          <p class="text-sm">
            {sync.treeName
              ? $t('family_in_step_with', { values: { tree: sync.treeName } })
              : $t('family_in_step_with_other')}
          </p>
          <div class="-ms-2 mt-1 flex">
            {#if sync.treeId}
              <Button
                size="tiny"
                shape="round"
                variant="ghost"
                leadingIcon={mdiOpenInNew}
                href={Route.viewFamilyTree({ id: sync.treeId })}
              >
                {$t('open')}
              </Button>
            {/if}
            <Button
              size="tiny"
              shape="round"
              variant="ghost"
              color="secondary"
              onclick={() => void onApply([{ type: Op.SyncRemove, syncId: sync.id }], $t('family_link_ended'))}
            >
              {$t('family_end_link')}
            </Button>
          </div>
        </div>
      {/each}

      {#if manager.layout.joined.includes(id) || manager.hidden.includes(id)}
        {const isHidden = $derived(manager.hidden.includes(id))}
        <div class="-ms-3">
          <Button
            variant="ghost"
            color="secondary"
            size="small"
            shape="round"
            onclick={() => (isHidden ? manager.showFamily(id) : manager.hideFamily(id))}
          >
            {$t(isHidden ? 'family_show_family_of' : 'family_hide_family_of', {
              values: { name: firstName(member.name) || $t('family_unnamed') },
            })}
          </Button>
        </div>
      {/if}

      {#if canEdit}
        <div class="-ms-3 flex flex-col items-start">
          <Button
            variant="ghost"
            color="secondary"
            size="small"
            shape="round"
            onclick={() =>
              void onApply([{ type: Op.OpeningSet, memberId: graph.openingMemberId === id ? undefined : id }])}
          >
            {graph.openingMemberId === id ? $t('family_opens_here') : $t('family_open_here')}
          </Button>
          <Button
            variant="ghost"
            color="danger"
            size="small"
            shape="round"
            leadingIcon={mdiTrashCanOutline}
            onclick={() => onRemove(id)}
          >
            {$t('family_remove_person')}
          </Button>
        </div>
      {/if}
    </div>
  {/key}
</aside>
