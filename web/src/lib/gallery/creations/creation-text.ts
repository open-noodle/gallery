import {
  CreationLook,
  CreationMake,
  CreationOften,
  CreationWhen,
  type CreationResponseDto,
  type CreationRuleResponseDto,
} from '@immich/sdk';
import type { MessageFormatter } from 'svelte-i18n';

export const whenText = ($t: MessageFormatter, when: CreationWhen) =>
  ({
    [CreationWhen.Trip]: $t('creation_when_trip'),
    [CreationWhen.Person]: $t('creation_when_person'),
    [CreationWhen.Pet]: $t('creation_when_pet'),
    [CreationWhen.Favorite]: $t('creation_when_favorite'),
    [CreationWhen.Words]: $t('creation_when_words'),
    [CreationWhen.Burst]: $t('creation_when_burst'),
    [CreationWhen.Place]: $t('creation_when_place'),
  })[when];

export const makeText = ($t: MessageFormatter, make: CreationMake) =>
  ({
    [CreationMake.Collage]: $t('creation_make_collage'),
    [CreationMake.Strip]: $t('creation_make_strip'),
    [CreationMake.Styled]: $t('creation_make_styled'),
    [CreationMake.ThenAndNow]: $t('creation_make_then_and_now'),
  })[make];

export const lookText = ($t: MessageFormatter, look: CreationLook) =>
  ({
    [CreationLook.None]: $t('creation_look_none'),
    [CreationLook.Golden]: $t('creation_look_golden'),
    [CreationLook.Film]: $t('creation_look_film'),
    [CreationLook.Noir]: $t('creation_look_noir'),
    [CreationLook.Lively]: $t('creation_look_lively'),
    [CreationLook.Candy]: $t('creation_look_candy'),
  })[look];

export const oftenText = ($t: MessageFormatter, often: CreationOften) =>
  ({
    [CreationOften.Day]: $t('creation_often_day'),
    [CreationOften.Week]: $t('creation_often_week'),
    [CreationOften.Month]: $t('creation_often_month'),
  })[often];

/** The name somebody gave their rule, or the translated one of a rule everybody has. */
export const ruleName = (
  $t: MessageFormatter,
  { fixedKey, name }: Pick<CreationRuleResponseDto, 'fixedKey' | 'name'>,
) => {
  switch (fixedKey) {
    case 'trip_collage': {
      return $t('creation_fixed_trip_collage');
    }
    case 'golden_hour': {
      return $t('creation_fixed_golden_hour');
    }
    case 'favorite_noir': {
      return $t('creation_fixed_favorite_noir');
    }
    case 'photo_booth': {
      return $t('creation_fixed_photo_booth');
    }
    case 'pet_collage': {
      return $t('creation_fixed_pet_collage');
    }
    case 'then_and_now': {
      return $t('creation_fixed_then_and_now');
    }
    default: {
      return name;
    }
  }
};

/** What a rule does, in one line. */
export const ruleText = ($t: MessageFormatter, rule: CreationRuleResponseDto) =>
  [
    rule.fixedKey === 'golden_hour' ? $t('creation_why_golden_hour') : rule.words || whenText($t, rule.when),
    makeText($t, rule.make),
    ...(rule.look === CreationLook.None ? [] : [lookText($t, rule.look)]),
    oftenText($t, rule.often),
  ].join(' · ');

export const creationTitle = ($t: MessageFormatter, { make, look }: Pick<CreationResponseDto, 'make' | 'look'>) =>
  make === CreationMake.Styled && look !== CreationLook.None ? lookText($t, look) : makeText($t, make);

/** Why this creation exists: every one says so. */
export const creationReason = (
  $t: MessageFormatter,
  { rule, when, place }: Pick<CreationResponseDto, 'rule' | 'when' | 'place'>,
) => {
  let reason = whenText($t, when);
  if (rule && !rule.fixedKey) {
    reason = $t('creation_why_own', { values: { name: rule.name } });
  } else if (rule?.fixedKey === 'golden_hour') {
    reason = $t('creation_why_golden_hour');
  }
  return place ? `${reason} · ${place}` : reason;
};

/** A then and now compares one person, or one place. */
export const makesFor = (when: CreationWhen) =>
  Object.values(CreationMake).filter(
    (make) => make !== CreationMake.ThenAndNow || when === CreationWhen.Person || when === CreationWhen.Place,
  );
