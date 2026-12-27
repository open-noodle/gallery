import { WorkflowType } from 'src/enum.js';
import { workflowPrivateClaim, workflowPrivateScope } from 'src/gallery/utils/workflow-private.js';

describe('workflowPrivateScope', () => {
  it("is the asset workflow's trigger photo", () => {
    expect(workflowPrivateScope(WorkflowType.AssetV1, 'asset-1')).toEqual({ workflowAssetIds: ['asset-1'] });
  });

  it('is nothing without a photo', () => {
    expect(workflowPrivateScope(WorkflowType.AssetV1)).toEqual({});
  });
});

describe('workflowPrivateClaim', () => {
  it('reads the photo ids back from a token', () => {
    expect(workflowPrivateClaim({ workflowAssetIds: ['asset-1'] })).toEqual({ workflowAssetIds: ['asset-1'] });
  });

  it.each([
    ['no claim', {}],
    ['a string', { workflowAssetIds: 'asset-1' }],
    ['a non-string id', { workflowAssetIds: [1] }],
  ])('is nothing for %s', (_label, token) => {
    expect(workflowPrivateClaim(token as never)).toEqual({});
  });
});
