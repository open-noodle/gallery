import type { MessageFormatter } from 'svelte-i18n';

/** The name and the mood of every loop. Spelled out, so the check for unused strings finds them. */
export const trackNames = ($t: MessageFormatter): Record<string, [name: string, mood: string]> => ({
  daylight: [$t('recap_music_daylight'), $t('recap_music_daylight_mood')],
  neon: [$t('recap_music_neon'), $t('recap_music_neon_mood')],
  sunday: [$t('recap_music_sunday'), $t('recap_music_sunday_mood')],
  stars: [$t('recap_music_stars'), $t('recap_music_stars_mood')],
  finish: [$t('recap_music_finish'), $t('recap_music_finish_mood')],
  sleigh: [$t('recap_music_sleigh'), $t('recap_music_sleigh_mood')],
  candle: [$t('recap_music_candle'), $t('recap_music_candle_mood')],
  midnight: [$t('recap_music_midnight'), $t('recap_music_midnight_mood')],
  moon: [$t('recap_music_moon'), $t('recap_music_moon_mood')],
  letter: [$t('recap_music_letter'), $t('recap_music_letter_mood')],
  parade: [$t('recap_music_parade'), $t('recap_music_parade_mood')],
  waves: [$t('recap_music_waves'), $t('recap_music_waves_mood')],
  spring: [$t('recap_music_spring'), $t('recap_music_spring_mood')],
  summer: [$t('recap_music_summer'), $t('recap_music_summer_mood')],
  fall: [$t('recap_music_fall'), $t('recap_music_fall_mood')],
  frost: [$t('recap_music_frost'), $t('recap_music_frost_mood')],
});
