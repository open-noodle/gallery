import type { FamilyMemberResponseDto } from '@immich/sdk';

const PATTERN = /^(\d{4})(?:-(\d{2})(?:-(\d{2}))?)?$/;

/** A date as the API takes it, or undefined when the text is not one. Empty text is null. */
export const parseFamilyDate = (text: string): string | null | undefined => {
  const value = text.trim().replaceAll('/', '-').replaceAll('.', '-');
  if (value === '') {
    return null;
  }
  const match = PATTERN.exec(value);
  if (!match) {
    return;
  }
  const [year, month, day] = [Number(match[1]), Number(match[2] ?? 1), Number(match[3] ?? 1)];
  // setUTCFullYear rather than the constructor, which reads years below 100 as 19xx.
  const date = new Date(0);
  date.setUTCFullYear(year, month - 1, day);
  const isReal = year >= 1 && date.getUTCMonth() === month - 1 && date.getUTCDate() === day;
  return isReal ? value : undefined;
};

type Years = Pick<
  FamilyMemberResponseDto,
  'born' | 'died' | 'bornApprox' | 'diedApprox' | 'isDeceased' | 'isPlaceholder'
>;
const year = (date: string | null, isApprox: boolean) =>
  date ? `${isApprox ? '~' : ''}${Number(date.slice(0, 4))}` : '';

/** The line under a name: which words, and the years for them. */
export const lifespan = (member: Years): { key: string; values: Record<string, string> } => {
  const born = year(member.born, member.bornApprox);
  const died = year(member.died, member.diedApprox);
  const values = { born, died };
  if (member.isPlaceholder) {
    return { key: 'family_add_a_name', values };
  }
  if (born && died) {
    return { key: 'family_years_both', values };
  }
  if (born) {
    return { key: member.isDeceased ? 'family_years_born_deceased' : 'family_years_born', values };
  }
  if (died) {
    return { key: 'family_years_died', values };
  }
  return { key: member.isDeceased ? 'family_years_deceased' : 'family_years_unknown', values };
};
