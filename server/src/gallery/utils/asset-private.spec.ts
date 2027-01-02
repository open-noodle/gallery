import { privateViewer } from 'src/gallery/utils/asset-private.js';
import { factory } from 'test/small.factory.js';

// Who the private check treats as the viewer (specs/2026-12-27-private-mode-design.md, "Who may see or act on a
// private photo"): a session, a workflow run processing one photo, or nobody.
describe('privateViewer', () => {
  const user = { id: 'user-1' };

  it('is the user and their session for a request on a session', () => {
    expect(privateViewer(factory.auth({ user, session: { id: 'session-1' } }))).toEqual({
      userId: 'user-1',
      sessionId: 'session-1',
    });
  });

  it('is the owner and the one photo it processes, for a workflow run', () => {
    expect(privateViewer({ user: { id: 'user-1' }, workflowAssetIds: ['asset-1'] } as never)).toEqual({
      userId: 'user-1',
      workflowAssetIds: ['asset-1'],
    });
  });

  it('takes the photo over the placeholder session a workflow write carries', () => {
    expect(
      privateViewer({ user: { id: 'user-1' }, session: { id: 'placeholder' }, workflowAssetIds: ['asset-1'] } as never),
    ).toEqual({ userId: 'user-1', workflowAssetIds: ['asset-1'] });
  });

  it.each([
    ['a shared link', factory.auth({ user, sharedLink: {} })],
    ['an API key', factory.auth({ user, apiKey: {} })],
    ['no session', { user } as never],
    ['nothing', undefined],
  ])('is nobody for %s', (_label, auth) => {
    expect(privateViewer(auth)).toBeUndefined();
  });

  it('is nobody for a shared link or API key, even carrying a workflow photo', () => {
    expect(privateViewer({ ...factory.auth({ user, sharedLink: {} }), workflowAssetIds: ['asset-1'] })).toBeUndefined();
    expect(privateViewer({ ...factory.auth({ user, apiKey: {} }), workflowAssetIds: ['asset-1'] })).toBeUndefined();
  });
});
