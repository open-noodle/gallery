<script lang="ts">
  import { portraitTools } from '#lib/gallery/edit/portrait-tools.svelte.ts';

  /** Lies over the photo in Portrait: a tap chooses what stays sharp. The Focus slider does the same with keys. */
</script>

<!-- svelte-ignore a11y_no_static_element_interactions, a11y_click_events_have_key_events -->
<div class="absolute inset-0 cursor-crosshair" onclick={(event) => portraitTools.tap(event)} data-testid="portrait-tap">
  {#if portraitTools.tapped}
    {#key portraitTools.tapped}
      <div
        class="mark pointer-events-none absolute size-16 -translate-1/2 rounded-sm border-2 border-yellow-400"
        style:left={`${portraitTools.tapped.x * 100}%`}
        style:top={`${portraitTools.tapped.y * 100}%`}
      ></div>
    {/key}
  {/if}
</div>

<style>
  .mark {
    animation: mark 1.4s ease-out forwards;
  }

  @keyframes mark {
    0% {
      scale: 1.4;
    }
    20%,
    70% {
      scale: 1;
      opacity: 1;
    }
    100% {
      opacity: 0;
    }
  }

  @media (prefers-reduced-motion: reduce) {
    @keyframes mark {
      70% {
        opacity: 1;
      }
      100% {
        opacity: 0;
      }
    }
  }
</style>
