<script lang="ts">
  import OwnStickers from '#lib/gallery/edit/OwnStickers.svelte';
  import type { EmojiGroup } from '#lib/gallery/edit/emoji.ts';
  import { editorStickerTone, editorStickers } from '#lib/gallery/stores/preferences.store.ts';
  import { Icon, LoadingSpinner } from '@immich/ui';
  import { mdiHistory } from '@mdi/js';
  import { t } from 'svelte-i18n';

  /** Your own pictures and every emoji, to put on a photo or a collage as a sticker. */
  type Props = { onchoose: (emoji: string) => void; onpicture: (id: string) => void };
  let { onchoose, onpicture }: Props = $props();

  const RECENT = 16;
  const loading = import('#lib/gallery/edit/emoji.ts');

  let query = $state('');
  let group = $state<EmojiGroup | 'recent'>($editorStickers.length > 0 ? 'recent' : 'smileys');

  const choose = (emoji: string) => {
    $editorStickers = [emoji, ...$editorStickers.filter((each) => each !== emoji)].slice(0, RECENT);
    onchoose(emoji);
  };

  const chip =
    'flex size-8 shrink-0 items-center justify-center rounded-lg border-2 border-transparent text-xl hover:bg-gray-200 aria-pressed:border-primary dark:hover:bg-white/10';
</script>

<OwnStickers onchoose={onpicture} />

{#await loading}
  <div class="flex justify-center py-8"><LoadingSpinner /></div>
{:then { EMOJI_GROUPS, TONES, emojiOf, findEmoji, withTone }}
  {const found = $derived.by(() => {
    if (query.trim()) {
      return findEmoji(query);
    }
    return group === 'recent' ? [] : emojiOf(group);
  })}
  <section class="flex flex-col gap-3" aria-label={$t('editor_markup_sticker')} data-testid="stickers">
    <input
      type="search"
      class="w-full rounded-xl bg-gray-200 px-3 py-2 text-base dark:bg-white/10"
      placeholder={$t('editor_sticker_search')}
      aria-label={$t('editor_sticker_search')}
      bind:value={query}
    />
    {#if !query.trim()}
      <div class="flex flex-wrap gap-0.5" role="group" aria-label={$t('editor_sticker_groups')}>
        {#if $editorStickers.length > 0}
          <button
            type="button"
            class={chip}
            aria-pressed={group === 'recent'}
            aria-label={$t('recent')}
            title={$t('recent')}
            onclick={() => (group = 'recent')}
          >
            <Icon icon={mdiHistory} size="22" />
          </button>
        {/if}
        {#each EMOJI_GROUPS as id (id)}
          <button
            type="button"
            class={chip}
            aria-pressed={group === id}
            aria-label={$t(`editor_sticker_${id}`)}
            title={$t(`editor_sticker_${id}`)}
            onclick={() => (group = id)}
          >
            {emojiOf(id)[0].emoji}
          </button>
        {/each}
      </div>
    {/if}
    {#if found.some(({ hasTone }) => hasTone)}
      <div class="flex gap-1" role="group" aria-label={$t('editor_sticker_tone')}>
        {#each TONES as tone, index (tone)}
          <button
            type="button"
            class={chip}
            aria-pressed={$editorStickerTone === index}
            aria-label={$t('editor_sticker_tone_number', { values: { number: index + 1 } })}
            onclick={() => ($editorStickerTone = index)}
          >
            {`✋${tone}`}
          </button>
        {/each}
      </div>
    {/if}
    <div class="grid max-h-72 immich-scrollbar grid-cols-6 gap-1 overflow-y-auto" data-testid="sticker-grid">
      {#if !query.trim() && group === 'recent'}
        {#each $editorStickers as emoji (emoji)}
          <button type="button" class={[chip, 'size-auto! h-11! text-3xl!']} onclick={() => choose(emoji)}>
            {emoji}
          </button>
        {/each}
      {:else}
        {#each found as each (each.emoji)}
          {const emoji = $derived(withTone(each, $editorStickerTone))}
          <button
            type="button"
            class={[chip, 'size-auto! h-11! text-3xl!']}
            aria-label={each.name}
            title={each.name}
            onclick={() => choose(emoji)}
          >
            {emoji}
          </button>
        {/each}
      {/if}
    </div>
    {#if query.trim() && found.length === 0}
      <p class="text-sm opacity-70">{$t('no_results')}</p>
    {/if}
  </section>
{/await}
