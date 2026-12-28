<script lang="ts">
  import { Button } from '@immich/ui';
  import { t } from 'svelte-i18n';

  /**
  The owner's face picker's "Create person" beside the search field (#1367): the typed name goes
  to the new person, as it already does in the space picker (`SpacePersonSidePanel`). The owner's
  panel stages the change and writes it on "Done", like every other edit there.
  */
  type Props = {
    name: string;
    label?: string;
    onCreate: (name: string) => void | Promise<void>;
  };

  let { name, label = $t('create_person'), onCreate }: Props = $props();

  const trimmed = $derived(name.trim());
</script>

<Button size="small" disabled={!trimmed} onclick={() => void onCreate(trimmed)} data-testid="create-named-person">
  {label}
</Button>
