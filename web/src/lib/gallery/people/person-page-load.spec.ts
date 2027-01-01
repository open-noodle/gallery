import { sdkMock } from '#lib/gallery/__mocks__/sdk.mock.ts';

const { rememberMerge } = await import('./merged-people');
const { getPersonOrUnavailable, getSpacePersonOrUnavailable, spacePersonRouteFor } = await import('./person-page-load');

const url = new URL('https://g.test/people/person-1');

const httpError = (status: number) => Object.assign(new Error('server detail'), { status });

describe('getPersonOrUnavailable', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    sessionStorage.clear();
    sdkMock.isHttpError.mockImplementation((value) => typeof (value as { status?: unknown }).status === 'number');
  });

  it('returns the person', async () => {
    const person = { id: 'person-1' };
    sdkMock.getPerson.mockResolvedValue(person as never);

    await expect(getPersonOrUnavailable('person-1', url)).resolves.toBe(person);
  });

  it.each([400, 404])('turns a %s into the unavailable page without the server detail', async (status) => {
    sdkMock.getPerson.mockRejectedValue(httpError(status));

    await expect(getPersonOrUnavailable('person-1', url)).rejects.toMatchObject({
      status: 404,
      body: { message: 'Person unavailable' },
    });
  });

  it.each([401, 500])('keeps a %s as a real error', async (status) => {
    const failure = httpError(status);
    sdkMock.getPerson.mockRejectedValue(failure);

    await expect(getPersonOrUnavailable('person-1', url)).rejects.toBe(failure);
  });
});

describe('an address of somebody who was merged away', () => {
  beforeEach(() => {
    vi.resetAllMocks();
    sessionStorage.clear();
    sdkMock.isHttpError.mockReturnValue(true);
    sdkMock.getPerson.mockRejectedValue(httpError(400));
  });

  it('leads to the person they became, keeping the open photo and the query', async () => {
    rememberMerge([{ id: 'person-1' }], { id: 'person-2' });

    const opened = new URL('https://g.test/people/person-1/photos/a?previousRoute=%2Fpeople');
    await expect(getPersonOrUnavailable('person-1', opened)).rejects.toMatchObject({
      location: '/people/person-2/photos/a?previousRoute=%2Fpeople',
    });
  });

  it('follows one merge after another, also when somebody merged away came back', async () => {
    rememberMerge([{ id: 'person-1' }], { id: 'person-2' });
    rememberMerge([{ id: 'person-2' }], { id: 'person-3' });
    await expect(getPersonOrUnavailable('person-1', url)).rejects.toMatchObject({ location: '/people/person-3' });

    rememberMerge([{ id: 'person-3' }], { id: 'person-2' });
    await expect(getPersonOrUnavailable('person-1', url)).rejects.toMatchObject({ location: '/people/person-2' });
  });

  it('knows a space person by their profile too', async () => {
    rememberMerge([{ id: 'group', primaryProfile: { id: 'person-1' } }], { id: 'person-2' });
    await expect(getPersonOrUnavailable('person-1', url)).rejects.toMatchObject({ location: '/people/person-2' });
  });

  it('is replaced in the address bar when Back opened it', async () => {
    const before = location.href;
    history.pushState({ kept: true }, '', '/people/person-1?previousRoute=%2Fpeople');
    rememberMerge([{ id: 'person-1' }], { id: 'person-2' });

    await expect(getPersonOrUnavailable('person-1', new URL(location.href))).rejects.toBeDefined();
    expect(location.pathname + location.search).toBe('/people/person-2?previousRoute=%2Fpeople');
    expect(history.state).toEqual({ kept: true });
    history.replaceState({}, '', before);
  });
});

describe('getSpacePersonOrUnavailable', () => {
  const params = { spaceId: 'space', personId: 'person-1' };
  const spaceUrl = new URL('https://g.test/spaces/space/people/person-1');

  beforeEach(() => {
    vi.resetAllMocks();
    sessionStorage.clear();
    sdkMock.isHttpError.mockReturnValue(true);
    sdkMock.getSpacePerson.mockRejectedValue(httpError(400));
    sdkMock.getSpacePersonStatistics.mockRejectedValue(httpError(400));
  });

  it('leads to the person they became in the space', async () => {
    rememberMerge([{ id: 'person-1' }], { id: 'person-2' });
    await expect(getSpacePersonOrUnavailable(params, spaceUrl, Promise.resolve())).rejects.toMatchObject({
      location: '/spaces/space/people/person-2',
    });
  });

  it('is the unavailable page when nobody knows who they became', async () => {
    await expect(getSpacePersonOrUnavailable(params, spaceUrl, Promise.resolve())).rejects.toMatchObject({
      status: 404,
      body: { message: 'Person unavailable' },
    });
  });

  it('stays an error of the space when the space cannot be read', async () => {
    const failure = httpError(403);
    await expect(getSpacePersonOrUnavailable(params, spaceUrl, Promise.reject(failure))).rejects.toBe(failure);
  });
});

describe('spacePersonRouteFor', () => {
  const opened = { id: 'owner-person', primaryProfile: { type: 'space-person', id: 'space-person', spaceId: 'space' } };

  it('sends another member to the space page for that person', () => {
    expect(spacePersonRouteFor(opened as never, new URL('https://g.test/people/owner-person'))).toBe(
      '/spaces/space/people/space-person',
    );
  });

  it('keeps the open photo and the query', () => {
    expect(
      spacePersonRouteFor(
        opened as never,
        new URL('https://g.test/people/owner-person/photos/a?previousRoute=%2Fx'),
        'a',
      ),
    ).toBe('/spaces/space/people/space-person/photos/a?previousRoute=%2Fx');
  });

  it.each([
    ['a personal person', { id: 'p' }],
    ['a person owned by the viewer', { id: 'p', primaryProfile: { type: 'user-person', id: 'p' } }],
    [
      'a page already opened through the space profile',
      { id: 's', primaryProfile: { type: 'space-person', id: 's', spaceId: 'x' } },
    ],
  ])('leaves %s on the people page', (_name, person) => {
    expect(spacePersonRouteFor(person as never, new URL('https://g.test/people/p'))).toBeUndefined();
  });
});
