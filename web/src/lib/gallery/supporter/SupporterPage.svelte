<script lang="ts">
  import SupporterArt from '#lib/gallery/supporter/SupporterArt.svelte';
  import {
    AMOUNTS,
    DEFAULT_AMOUNT,
    MAX_AMOUNT,
    MIN_AMOUNT,
    PENDING_KEY,
    addMonths,
    formatNames,
    formatSupporterDay,
    monthsFor,
    readKeyFromHash,
  } from '#lib/gallery/supporter/supporter-amounts.ts';
  import { mark, meadowFlower, photosFlower, ringFlower, spotFlower } from '#lib/gallery/supporter/supporter-art.ts';
  import { celebrate } from '#lib/gallery/supporter/supporter-celebration.ts';
  import { supporterManager } from '#lib/gallery/supporter/supporter-manager.svelte.ts';
  import { authManager } from '#lib/managers/auth-manager.svelte.ts';
  import { locale } from '#lib/stores/preferences.store.ts';
  import { getAssetMediaUrl } from '#lib/utils.ts';
  import { AssetMediaSize, AssetTypeEnum, searchRandom } from '@immich/sdk';
  import { onMount, tick } from 'svelte';
  import { t } from 'svelte-i18n';
  import { goto } from '$app/navigation';

  // The supporter page (specs/2026-12-21-supporter-program-design.md): one screen to give, paste a key, or say thanks.
  type Step = 'ask' | 'key' | 'thanks';

  const info = $derived(supporterManager.state);
  const name = $derived(authManager.user.name ?? '');
  const active = $derived(info?.badge === 'supporter');
  const gave = $derived(info?.badge !== undefined && info.badge !== 'none');

  let step = $state<Step>('ask');
  let amount = $state<number>(DEFAULT_AMOUNT);
  let other = $state(false);
  let keyText = $state('');
  let keyError = $state<'invalid' | 'failed' | null>(null);
  let thanksAgain = $state(false);
  let photoUrls = $state<string[]>([]);
  let returnUrl = $state('');
  let thanksFlower = $state<HTMLElement>();

  // The thank-you screen celebrates once each time it opens: fireworks, and confetti from the flower.
  $effect(() => {
    if (step !== 'thanks') {
      return;
    }
    let stop = () => {};
    void tick().then(() => {
      const box = thanksFlower?.getBoundingClientRect();
      stop = celebrate(
        box ? { x: box.left + box.width / 2, y: box.top + box.height / 2 } : { x: innerWidth / 2, y: innerHeight / 3 },
      );
    });
    return () => stop();
  });

  const months = $derived(monthsFor(amount));
  const valid = $derived(Number.isSafeInteger(amount) && amount >= MIN_AMOUNT && amount <= MAX_AMOUNT);
  const day = (value: string) => formatSupporterDay(value, $locale);
  const monthsLabel = (count: number) =>
    count >= 12 && count % 12 === 0
      ? $t('supporter_years', { values: { count: count / 12 } })
      : $t('supporter_months', { values: { count } });

  const redeem = async (key: string) => {
    const before = supporterManager.state;
    const result = await supporterManager.redeem(key.trim());
    if (typeof result === 'string') {
      // Keep the key where the member can see it and try again; nothing is lost. Only a server or network failure
      // keeps it for the next visit too: a key the server rejected would just be refused again.
      if (result === 'invalid') {
        sessionStorage.removeItem(PENDING_KEY);
      }
      keyText = key.trim();
      keyError = result;
      step = 'key';
      return;
    }
    sessionStorage.removeItem(PENDING_KEY);
    thanksAgain = before?.badge !== undefined && before.badge !== 'none';
    step = 'thanks';
  };

  onMount(async () => {
    returnUrl = location.origin;
    const fromHash = readKeyFromHash(location.hash);
    if (fromHash) {
      sessionStorage.setItem(PENDING_KEY, fromHash);
      history.replaceState(history.state, '', location.pathname + location.search);
    }
    const key = fromHash ?? sessionStorage.getItem(PENDING_KEY);
    if (key) {
      await supporterManager.load();
      await redeem(key);
      return;
    }
    await supporterManager.opened();
  });

  $effect(() => {
    if (info?.design === 'C' && info.flower === 1 && photoUrls.length === 0) {
      void searchRandom({ randomSearchDto: { size: 5, type: AssetTypeEnum.Image } })
        .then((assets) => {
          photoUrls = assets.map((asset) => getAssetMediaUrl({ id: asset.id, size: AssetMediaSize.Thumbnail }));
        })
        .catch(() => {});
    }
  });

  const leave = async () => {
    if (!gave) {
      await supporterManager.notNow();
    }
    await goto('/photos');
  };

  const flowerArt = $derived.by(() => {
    switch (info?.flower) {
      case 1: {
        return photosFlower(photoUrls);
      }
      case 2: {
        return ringFlower(name);
      }
      case 4: {
        return spotFlower();
      }
      default: {
        return meadowFlower(name);
      }
    }
  });

  const supportersTitle = $derived.by(() => {
    if (!info || info.isMine) {
      return '';
    }
    return info.supporters.length > 0
      ? $t('supporter_covered_named', {
          values: { names: formatNames(info.supporters, $locale), count: info.supporters.length },
        })
      : $t('supporter_covered_anonymous');
  });

  const gives = $derived.by(() => {
    if (!valid) {
      return $t('supporter_gives_min');
    }
    if (months < 1) {
      return active
        ? $t('supporter_gives_small_active', { values: { amount } })
        : $t('supporter_gives_small', { values: { amount } });
    }
    if (active && info?.until) {
      return $t('supporter_gives_adds', {
        values: { months: monthsLabel(months), date: day(addMonths(info.until, months)) },
      });
    }
    return $t('supporter_gives_months', { values: { months: monthsLabel(months) } });
  });
</script>

{#if info}
  <section class="supporter-page" aria-label={$t('supporter_page_title')}>
    {#if step === 'thanks'}
      <div class="supporter-col supporter-celebrating">
        <div class="supporter-thanks-flower" bind:this={thanksFlower}>
          <SupporterArt svg={mark(true)} />
        </div>
        <h1 class="supporter-pop">{thanksAgain ? $t('supporter_thank_you_again') : $t('supporter_thank_you')}</h1>
        {#if info.badge === 'supporter' && info.until}
          <p class="supporter-until-label">{$t('supporter_until_label')}</p>
          <p class="supporter-until-date" data-testid="supporter-until-date">{day(info.until)}</p>
        {/if}
        <p class="supporter-lead supporter-rise">{$t('supporter_thank_you_small')}</p>
        <button type="button" class="supporter-go supporter-rise" onclick={() => goto('/photos')}>
          {$t('supporter_back_to_photos')}
        </button>
      </div>
    {:else if step === 'key'}
      <button type="button" class="supporter-back" onclick={() => (step = 'ask')}>{$t('back')}</button>
      <div class="supporter-col">
        <SupporterArt svg={mark(false)} />
        <h1>{$t('supporter_enter_key')}</h1>
        <p class="supporter-lead">{$t('supporter_enter_key_body')}</p>
        <form
          onsubmit={(event) => {
            event.preventDefault();
            keyError = null;
            void redeem(keyText);
          }}
        >
          <input
            class="supporter-in"
            bind:value={keyText}
            aria-label={$t('supporter_key_label')}
            aria-invalid={keyError === 'invalid'}
            placeholder="GS1-…"
            autocomplete="off"
            spellcheck="false"
          />
          {#if keyError}
            <p class="supporter-error" role="alert">
              {keyError === 'invalid' ? $t('supporter_key_invalid') : $t('supporter_key_failed')}
            </p>
          {/if}
          <button type="submit" class="supporter-go" disabled={!keyText.trim()}>{$t('supporter_activate')}</button>
        </form>
      </div>
    {:else}
      <button type="button" class="supporter-x" onclick={leave}>
        {gave ? $t('close') : $t('supporter_not_now')}
      </button>
      <div class="supporter-col" class:supporter-letter={!gave && info.design === 'B'}>
        {#if active}
          <SupporterArt svg={mark(true)} />
          {#if info.isMine}
            <h1>{$t('supporter_active_title')}</h1>
            <p class="supporter-lead">{$t('supporter_active_body', { values: { date: day(info.until!) } })}</p>
          {:else}
            <h1>{supportersTitle}</h1>
            <p class="supporter-lead">{$t('supporter_covered_body', { values: { date: day(info.until!) } })}</p>
          {/if}
        {:else if gave}
          <SupporterArt svg={mark(true)} />
          <h1>{$t('supporter_past_title')}</h1>
          <p class="supporter-lead">{$t('supporter_past_body', { values: { date: day(info.endedOn!) } })}</p>
        {:else if info.design === 'A'}
          <SupporterArt svg={mark(true)} />
          <h1>{$t('supporter_a_title')}</h1>
          <p class="supporter-lead">{$t('supporter_a_body')}</p>
        {:else if info.design === 'B'}
          <SupporterArt svg={mark(true)} />
          <h1>{$t('supporter_b_title')}</h1>
          <p class="supporter-lead">
            {$t('supporter_b_body_1')} <strong>{$t('supporter_b_always_free')}</strong>
            {$t('supporter_b_body_2')}
          </p>
          <p class="supporter-sign">{$t('supporter_b_sign')}</p>
        {:else}
          <SupporterArt svg={flowerArt} />
          {#if info.flower === 4}
            <p class="supporter-cap">{$t('supporter_c_flower_yours', { values: { name } })}</p>
          {/if}
          <h1>{$t('supporter_c_title')}</h1>
          <p class="supporter-lead">{$t('supporter_c_body')}</p>
        {/if}

        <form method="POST" action="{info.checkoutUrl}/checkout">
          <input type="hidden" name="amount" value={amount} />
          <input type="hidden" name="design" value={info.design} />
          <input type="hidden" name="flower" value={info.flower} />
          <input type="hidden" name="returnUrl" value={returnUrl} />
          <div class="supporter-opts">
            {#each AMOUNTS as option (option)}
              <button
                type="button"
                aria-pressed={!other && amount === option}
                onclick={() => {
                  other = false;
                  amount = option;
                }}
              >
                €{option}<small>{monthsLabel(monthsFor(option))}</small>
              </button>
            {/each}
            <button type="button" aria-pressed={other} onclick={() => (other = true)}>
              {$t('supporter_other')}<small>{$t('supporter_other_from', { values: { amount: MIN_AMOUNT } })}</small>
            </button>
          </div>
          {#if other}
            <div class="supporter-own">
              <label for="supporter-own">€</label>
              <input
                id="supporter-own"
                type="number"
                inputmode="numeric"
                min={MIN_AMOUNT}
                max={MAX_AMOUNT}
                bind:value={amount}
                aria-label={$t('supporter_amount_label')}
              />
            </div>
          {/if}
          <p class="supporter-gives" aria-live="polite">{gives}</p>
          <button type="submit" class="supporter-go" disabled={!valid}>
            {active
              ? $t('supporter_add_button', { values: { amount: valid ? amount : '' } })
              : $t('supporter_give_button', { values: { amount: valid ? amount : '' } })}
          </button>
        </form>
        <p class="supporter-fine">
          {info.membersSeeEachOther ? $t('supporter_fine_visible') : $t('supporter_fine')}
        </p>
        <button type="button" class="supporter-lnk" onclick={() => (step = 'key')}>{$t('supporter_have_key')}</button>
      </div>
    {/if}
  </section>
{/if}

<style>
  .supporter-page {
    --supporter-off: light-dark(#aab1ba, #666b71);
    --supporter-panel: light-dark(#fff, #131314);
    --supporter-line: light-dark(#cfd6df, #45494e);
    --supporter-mute: light-dark(#5f6368, #a5abb1);
    --supporter-blue: light-dark(#0b57d0, #a8c7fa);
    --supporter-pick: light-dark(#d3e3fd, #0b3a80);
    /* Full window, over the app's own background, scrolling on its own when taller than the screen. */
    position: fixed;
    inset: 0;
    z-index: 50;
    overflow-y: auto;
    display: grid;
    place-items: center;
    padding: 64px 20px 40px;
    background: var(--supporter-panel);
  }
  .supporter-col {
    width: min(440px, 100%);
    text-align: center;
  }
  .supporter-col > :global(svg) {
    width: 76px;
    height: 76px;
    margin: 0 auto 22px;
  }
  .supporter-col > :global(svg.supporter-art) {
    display: block;
    width: 100%;
    height: auto;
    margin: 0 auto 24px;
  }
  .supporter-col > :global(svg.supporter-round) {
    width: min(250px, 72%);
  }
  .supporter-col > :global(svg.supporter-mine) {
    display: block;
    width: 176px;
    height: 176px;
    margin: 0 auto 20px;
  }
  .supporter-col :global(.supporter-few) {
    display: flex;
    flex-wrap: wrap;
    justify-content: center;
    gap: 10px;
    width: min(100%, 310px);
    margin: 0 auto 26px;
  }
  .supporter-col :global(.supporter-few svg) {
    width: 25px;
    opacity: 0.6;
  }
  .supporter-col :global(.supporter-field) {
    display: grid;
    grid-template-columns: repeat(7, 1fr);
    gap: 12px;
    width: min(100%, 330px);
    margin: 0 auto 24px;
  }
  .supporter-col :global(.supporter-field svg) {
    width: 100%;
    /* The petals reach the 35×35 box's edge, and the coloured one blooms past it: don't trim them. */
    overflow: visible;
  }
  .supporter-col :global(.supporter-field svg.supporter-off) {
    opacity: 0.55;
  }
  h1 {
    font-size: clamp(33px, 7vw, 46px);
    line-height: 1.05;
    letter-spacing: -0.025em;
    font-weight: 700;
    text-wrap: balance;
  }
  .supporter-lead {
    max-width: 38ch;
    margin: 16px auto 28px;
    font-size: 18px;
    text-wrap: pretty;
  }
  .supporter-letter {
    text-align: start;
  }
  .supporter-letter .supporter-lead {
    max-width: none;
    margin-inline: 0;
  }
  .supporter-letter > :global(svg) {
    margin-inline: 0;
  }
  .supporter-sign {
    margin: -10px 0 26px;
    font-size: 24px;
    font-weight: 600;
  }
  .supporter-cap {
    margin: -10px 0 22px;
    font-weight: 600;
  }
  .supporter-opts {
    display: grid;
    grid-template-columns: repeat(3, minmax(0, 1fr));
    gap: 8px;
  }
  .supporter-opts button {
    min-height: 64px;
    padding: 6px;
    border: 2px solid var(--supporter-line);
    border-radius: 18px;
    font-size: 20px;
    font-weight: 600;
  }
  .supporter-opts small {
    display: block;
    color: var(--supporter-mute);
    font-size: 13px;
    font-weight: 500;
    line-height: 1.2;
  }
  .supporter-opts [aria-pressed='true'] {
    border-color: var(--supporter-blue);
    background: var(--supporter-pick);
  }
  .supporter-opts [aria-pressed='true'] small {
    color: inherit;
  }
  .supporter-own {
    display: flex;
    justify-content: center;
    align-items: center;
    gap: 8px;
    margin-top: 12px;
    font-size: 20px;
    font-weight: 600;
  }
  .supporter-own input {
    width: 130px;
    height: 52px;
    padding: 0 14px;
    border: 2px solid var(--supporter-blue);
    border-radius: 16px;
    background: none;
    font-size: 20px;
  }
  .supporter-gives {
    min-height: 48px;
    margin: 14px 0 10px;
    color: var(--supporter-mute);
  }
  .supporter-go {
    width: 100%;
    min-height: 56px;
    padding: 8px 18px;
    border-radius: 28px;
    background: var(--supporter-blue);
    color: light-dark(#fff, #001d35);
    font-size: 18px;
    font-weight: 600;
  }
  .supporter-go:disabled {
    opacity: 0.4;
  }
  .supporter-fine {
    margin-top: 16px;
    color: var(--supporter-mute);
    font-size: 14px;
  }
  .supporter-lnk {
    min-height: 44px;
    padding: 0 6px;
    color: var(--supporter-blue);
    font-size: 15px;
    font-weight: 600;
  }
  .supporter-x,
  .supporter-back {
    position: absolute;
    top: 14px;
    min-width: 44px;
    min-height: 44px;
    padding: 0 14px;
    border-radius: 22px;
    color: var(--supporter-mute);
    font-weight: 500;
  }
  .supporter-x {
    inset-inline-end: 14px;
  }
  .supporter-back {
    inset-inline-start: 14px;
  }
  .supporter-in {
    width: 100%;
    height: 54px;
    margin-bottom: 12px;
    padding: 0 16px;
    border: 2px solid var(--supporter-line);
    border-radius: 16px;
    background: none;
    font-family: ui-monospace, monospace;
    font-size: 15px;
  }
  .supporter-error {
    margin: -4px 0 12px;
    color: light-dark(#b3261e, #f2b8b5);
  }
  @media (prefers-reduced-motion: no-preference) {
    .supporter-col :global(.supporter-mine),
    .supporter-col :global(.supporter-pop) {
      animation: supporter-bloom 0.9s cubic-bezier(0.3, 1.3, 0.5, 1) 0.2s backwards;
      transform-origin: center;
      transform-box: fill-box;
    }
  }
  .supporter-thanks-flower {
    display: inline-block;
    margin-bottom: 18px;
  }
  .supporter-thanks-flower :global(svg) {
    width: 112px;
    height: 112px;
    filter: drop-shadow(0 8px 24px #ecb32a55);
  }
  .supporter-until-label {
    margin: 22px 0 2px;
    font-size: 12px;
    font-weight: 600;
    letter-spacing: 0.14em;
    text-transform: uppercase;
    color: #8a8a8a;
  }
  .supporter-until-date {
    margin: 0;
    font-size: 34px;
    font-weight: 800;
    letter-spacing: -0.01em;
    background: linear-gradient(90deg, #4e82f3, #b17dff, #d72d26, #ecb32a, #6fc154);
    background-clip: text;
    color: transparent;
  }
  @media (prefers-reduced-motion: no-preference) {
    .supporter-thanks-flower {
      animation: supporter-spring 1.1s cubic-bezier(0.2, 1.6, 0.4, 1) both;
    }
    .supporter-pop {
      animation: supporter-pop-in 0.7s cubic-bezier(0.2, 1.5, 0.4, 1) 0.25s both;
    }
    .supporter-until-label {
      animation: supporter-rise-in 0.5s ease-out 0.5s both;
    }
    .supporter-until-date {
      background-size: 200% 100%;
      animation:
        supporter-pop-in 0.6s cubic-bezier(0.2, 1.7, 0.4, 1) 0.6s both,
        supporter-shimmer 4s ease-in-out 1.2s infinite alternate;
    }
    .supporter-rise {
      animation: supporter-rise-in 0.6s ease-out 0.8s both;
    }
  }
  @keyframes supporter-spring {
    from {
      transform: scale(0.2) rotate(-200deg);
      opacity: 0;
    }
    60% {
      opacity: 1;
    }
  }
  @keyframes supporter-pop-in {
    from {
      transform: translateY(18px) scale(0.8);
      opacity: 0;
    }
  }
  @keyframes supporter-rise-in {
    from {
      transform: translateY(14px);
      opacity: 0;
    }
  }
  @keyframes supporter-bloom {
    from {
      transform: rotate(-72deg) scale(0.3);
    }
  }
  @media (max-width: 640px) {
    .supporter-page {
      place-items: start center;
    }
  }
</style>
