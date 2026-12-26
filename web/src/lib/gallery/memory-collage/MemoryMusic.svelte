<script lang="ts">
  import type { MemoryPages } from '#lib/gallery/memory-collage/memory-pages.svelte.ts';
  import RecapMusicSheet from '#lib/gallery/recap/RecapMusicSheet.svelte';
  import { MusicChoice, PICKED } from '#lib/gallery/recap/music-choice.svelte.ts';
  import { videoViewerMuted } from '#lib/gallery/stores/preferences.store.ts';
  import { IconButton } from '@immich/ui';
  import { mdiMusicNote, mdiMusicNoteOff } from '@mdi/js';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  type Props = {
    collage: MemoryPages;
    paused: boolean;
    videoPlayer?: HTMLVideoElement;
    onChoosing: (isOpen: boolean) => void;
  };
  const { collage, paused, videoPlayer, onChoosing }: Props = $props();

  const choice = new MusicChoice('memory-music', PICKED);
  let isChoosing = $state(false);
  let isHidden = $state(false);

  $effect.pre(() => {
    if (collage.track) {
      choice.suggest(collage.track);
    }
  });
  onMount(() => {
    // svelte-ignore ownership_invalid_mutation
    collage.music = choice.music;
    const end = choice.start();
    return () => {
      collage.music = undefined;
      end();
    };
  });
  // a video that is heard goes first
  const follow = () =>
    choice.music.pause(isHidden || (!isChoosing && (paused || (videoPlayer !== undefined && !$videoViewerMuted))));
  $effect(follow);

  let wasPlaying = false;
  const show = (isOpen: boolean) => {
    isChoosing = isOpen;
    if (isOpen) {
      wasPlaying = !paused;
    }
    // a memory that was paused stays so
    if (wasPlaying) {
      onChoosing(isOpen);
    }
  };
</script>

<!-- opened from a link, the browser keeps the music silent until the first tap or key -->
<svelte:document
  onclickcapture={follow}
  onkeydowncapture={follow}
  onvisibilitychange={() => (isHidden = document.hidden)}
/>

<IconButton
  shape="round"
  variant="ghost"
  color="secondary"
  aria-label={$t('recap_music')}
  icon={choice.selected ? mdiMusicNote : mdiMusicNoteOff}
  onclick={() => show(true)}
/>

{#if isChoosing}
  <div class="fixed inset-0 z-10">
    <RecapMusicSheet
      selected={choice.selected}
      picked={collage.track}
      songName={choice.songName}
      onSelect={(id) => choice.choose(id)}
      onSong={(file) => choice.add(file)}
      onClose={() => show(false)}
    />
  </div>
{/if}
