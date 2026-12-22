<script lang="ts">
  import SupporterArt from '#lib/gallery/supporter/SupporterArt.svelte';
  import { formatSupporterDay } from '#lib/gallery/supporter/supporter-amounts.ts';
  import { mark } from '#lib/gallery/supporter/supporter-art.ts';
  import { supporterManager } from '#lib/gallery/supporter/supporter-manager.svelte.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { onMount } from 'svelte';
  import { t } from 'svelte-i18n';

  // The bottom-left supporter corner (specs/2026-12-21-supporter-program-design.md, "Corner"): the card the member's
  // state calls for, above the Storage card. The badge is SupporterBadge, below it.
  const SUPPORTER_PATH = '/supporter';
  const info = $derived(supporterManager.state);
  let nudging = $state(false);

  onMount(() => {
    void supporterManager.load();
  });

  $effect(() => {
    if (info?.nudge) {
      nudging = true;
      const timer = setTimeout(() => (nudging = false), 3500);
      return () => clearTimeout(timer);
    }
  });
</script>

{#if info && info.card !== 'none'}
  <div class="supporter-corner" data-testid="supporter-corner">
    {#if info.card === 'big'}
      <a class="supporter-loud" class:supporter-now={nudging} href={SUPPORTER_PATH} data-testid="supporter-card-big">
        <SupporterArt svg={mark(true)} />
        <b>{$t('supporter_big_title')}</b>
        <span class="supporter-loud-body">{$t('supporter_big_body')}</span>
        <i>{$t('supporter_big_button')}</i>
      </a>
    {:else if info.card === 'small'}
      <a class="supporter-loud supporter-calm" href={SUPPORTER_PATH} data-testid="supporter-card-small">
        <SupporterArt svg={mark(true)} />
        <span>
          <b>{info.badge === 'past' ? $t('supporter_thanks_title') : $t('supporter_big_title')}</b>
          <span class="supporter-loud-body">
            {info.badge === 'past'
              ? $t('supporter_ended_give_again', { values: { date: formatSupporterDay(info.endedOn!, $locale) } })
              : $t('supporter_small_body')}
          </span>
        </span>
      </a>
    {:else if info.card === 'thanks'}
      <a class="supporter-thanks" href={SUPPORTER_PATH} data-testid="supporter-card-thanks">
        <SupporterArt svg={mark(true)} />
        <span>
          <b>{$t('supporter_thanks_title')}</b><br />
          <span class="supporter-sub">
            {$t('supporter_ended_on', { values: { date: formatSupporterDay(info.endedOn!, $locale) } })}
          </span>
        </span>
      </a>
    {/if}
  </div>
{/if}

<style>
  .supporter-corner {
    --supporter-off: light-dark(#aab1ba, #666b71);
    display: flex;
    flex-direction: column;
    gap: 0.5rem;
    padding-inline-start: 1rem;
    font-size: 0.875rem;
    line-height: 1.35;
  }
  .supporter-loud {
    display: block;
    position: relative;
    padding: 18px 16px 16px;
    border-radius: 20px;
    background: #ecb32a;
    color: #1f1f1f;
    text-align: center;
    line-height: 1.3;
  }
  .supporter-loud :global(svg) {
    display: block;
    width: 64px;
    height: 64px;
    margin: 0 auto 8px;
    padding: 11px;
    border-radius: 50%;
    background: #fff;
  }
  .supporter-loud b {
    display: block;
    font-size: 21px;
    font-weight: 700;
    line-height: 1.1;
  }
  .supporter-loud-body {
    display: block;
    margin: 5px 0 12px;
    font-size: 14px;
  }
  .supporter-loud i {
    display: block;
    padding: 11px;
    border-radius: 22px;
    background: #1f1f1f;
    color: #fff;
    font-style: normal;
    font-weight: 600;
    font-size: 15px;
  }
  .supporter-loud:hover i {
    background: #000;
  }
  .supporter-calm {
    display: flex;
    align-items: center;
    gap: 12px;
    padding: 12px;
    text-align: start;
  }
  .supporter-calm :global(svg) {
    flex: none;
    width: 42px;
    height: 42px;
    margin: 0;
    padding: 7px;
  }
  .supporter-calm b {
    font-size: 17px;
  }
  .supporter-calm .supporter-loud-body {
    margin: 2px 0 0;
    font-size: 13px;
  }
  .supporter-thanks {
    display: flex;
    align-items: center;
    gap: 11px;
    padding: 14px;
    border-radius: 16px;
    background: light-dark(#fff, #131314);
  }
  .supporter-thanks :global(svg) {
    flex: none;
    width: 30px;
    height: 30px;
  }
  .supporter-sub {
    color: light-dark(#5f6368, #a5abb1);
    font-size: 13px;
  }
  .supporter-now {
    box-shadow: 0 0 0 4px #ecb32a66;
  }
  @media (prefers-reduced-motion: no-preference) {
    .supporter-now {
      box-shadow: none;
      animation: supporter-nudge 1.1s ease-in-out 3;
    }
  }
  @keyframes supporter-nudge {
    0%,
    100% {
      transform: none;
      box-shadow: 0 0 0 0 #ecb32a00;
    }
    30% {
      transform: scale(1.045) rotate(-1.2deg);
      box-shadow: 0 0 0 9px #ecb32a66;
    }
    60% {
      transform: scale(1.02) rotate(1deg);
      box-shadow: 0 0 0 16px #ecb32a00;
    }
  }
</style>
