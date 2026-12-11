// Gallery (#1366): the people search waits for a pause before it asks the server, and judges a response complete on
// the server's page (50 with shared spaces), not on 100. specs/2026-12-01-people-search-web-design.md.
import PeopleSearch from '#lib/components/faces-page/PeopleSearch.svelte';
import { peopleSearchDebounceMs } from '#lib/gallery/people/people-search-request.ts';
import * as sdk from '@immich/sdk';
import type { PersonResponseDto } from '@immich/sdk';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';

// A spec-local mock of searchPerson: in browser mode a spec's static imports are linked before a vi.mock inside an
// imported module (`sdk.mock.ts`) runs, so the shared SDK mock never reaches people-search-request.ts.
vi.mock('@immich/sdk', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@immich/sdk')>()),
  searchPerson: vi.fn(),
}));
const sdkMock = vi.mocked(sdk);

const people = (count: number) =>
  Array.from({ length: count }, (_, index) => ({ id: `p${index}`, name: `Ann ${index}` }) as PersonResponseDto);

const renderSearch = () =>
  render(PeopleSearch, { searchName: '', searchedPeopleLocal: [], type: 'input', withSharedSpaces: true });

const pause = () => new Promise((resolve) => setTimeout(resolve, peopleSearchDebounceMs * 2));

describe('PeopleSearch (Gallery request handling)', () => {
  beforeEach(() => {
    vi.resetAllMocks();
  });

  it('sends one request for a quickly typed name, after the pause', async () => {
    sdkMock.searchPerson.mockResolvedValue([]);
    await renderSearch();

    await userEvent.type(page.getByPlaceholder('name_or_nickname'), 'ann');
    await vi.waitFor(() => expect(sdkMock.searchPerson).toHaveBeenCalledTimes(1));
    await pause();

    expect(sdkMock.searchPerson).toHaveBeenCalledTimes(1);
    expect(sdkMock.searchPerson).toHaveBeenCalledWith(
      { name: 'ann', withSharedSpaces: true },
      { signal: expect.any(AbortSignal) },
    );
  });

  it('asks the server again when a full page of 50 came back', async () => {
    sdkMock.searchPerson.mockResolvedValue(people(50));
    await renderSearch();
    const input = page.getByPlaceholder('name_or_nickname');

    await userEvent.type(input, 'an');
    await vi.waitFor(() => expect(sdkMock.searchPerson).toHaveBeenCalledTimes(1));
    await pause();
    await userEvent.type(input, 'n');

    await vi.waitFor(() => expect(sdkMock.searchPerson).toHaveBeenCalledTimes(2));
    expect(sdkMock.searchPerson).toHaveBeenLastCalledWith(
      { name: 'ann', withSharedSpaces: true },
      { signal: expect.any(AbortSignal) },
    );
  });

  it('narrows locally when fewer than 50 came back', async () => {
    sdkMock.searchPerson.mockResolvedValue(people(49));
    await renderSearch();
    const input = page.getByPlaceholder('name_or_nickname');

    await userEvent.type(input, 'an');
    await vi.waitFor(() => expect(sdkMock.searchPerson).toHaveBeenCalledTimes(1));
    await pause();
    await userEvent.type(input, 'n');
    await pause();

    expect(sdkMock.searchPerson).toHaveBeenCalledTimes(1);
  });

  it('sends nothing when the field closes during the pause', async () => {
    const rendered = await renderSearch();

    await userEvent.type(page.getByPlaceholder('name_or_nickname'), 'ann');
    await rendered.unmount();
    await pause();

    expect(sdkMock.searchPerson).not.toHaveBeenCalled();
  });
});
