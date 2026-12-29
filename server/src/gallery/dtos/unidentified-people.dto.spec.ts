import { hasUnidentifiedPeopleBody, hasUnidentifiedPeopleQuery } from 'src/gallery/dtos/unidentified-people.dto.js';

describe('hasUnidentifiedPeople request field', () => {
  it('reads a query flag', () => {
    expect(hasUnidentifiedPeopleQuery.parse(undefined)).toBeUndefined();
    expect(hasUnidentifiedPeopleQuery.parse('true')).toBe(true);
    expect(hasUnidentifiedPeopleQuery.parse('false')).toBe(false);
    expect(hasUnidentifiedPeopleQuery.safeParse('maybe').success).toBe(false);
  });

  it('takes only a boolean in a body', () => {
    expect(hasUnidentifiedPeopleBody.parse(undefined)).toBeUndefined();
    expect(hasUnidentifiedPeopleBody.parse(true)).toBe(true);
    expect(hasUnidentifiedPeopleBody.safeParse('true').success).toBe(false);
  });
});
