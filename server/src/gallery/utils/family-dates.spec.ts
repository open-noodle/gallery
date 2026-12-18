import { isFamilyDate } from 'src/gallery/utils/family-dates.js';

describe('isFamilyDate', () => {
  it.each(['0001', '1791', '9999', '1791-01', '1791-12', '1900-02-28', '2000-02-29', '1796-02-29', '1791-12-31'])(
    'accepts %s',
    (value) => expect(isFamilyDate(value)).toBe(true),
  );

  it.each([
    '',
    '0000',
    '179',
    '17910',
    '1791-00',
    '1791-13',
    '1791-1',
    '1900-02-29',
    '1791-04-31',
    '1791-01-00',
    '1791-01-32',
    '1791-01-1',
    '-1791',
    '1791-01-01T00:00',
    ' 1791',
    'abcd',
  ])('refuses %j', (value) => expect(isFamilyDate(value)).toBe(false));
});
