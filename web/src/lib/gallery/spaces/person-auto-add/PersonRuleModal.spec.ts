import TestWrapper from '#lib/components/TestWrapper.svelte';
import PersonRuleModal from '#lib/gallery/spaces/person-auto-add/PersonRuleModal.svelte';
import PersonRuleOption from '#lib/gallery/spaces/person-auto-add/PersonRuleOption.svelte';
import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { eventManager } from '#lib/managers/event-manager.svelte.ts';
import { featureFlagsManager } from '#lib/managers/feature-flags-manager.svelte.ts';
import { queryClient } from '#lib/queries/client.ts';
import { getMyUserQuery } from '#lib/queries/user.query.ts';
import type { MockData } from '#test/common/data.ts';
import { test } from '#test/unit/fixtures.ts';
import { SpacePersonMode, SpacePersonResult, SpacePersonState, type SpacePersonRuleDto } from '@immich/sdk';
import type { Component } from 'svelte';
import { expect, vi } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';

const space = { spaceId: 'space', spaceName: 'Family', canEdit: () => true };
const profile = { personGroupId: 'profile', name: 'Maria' };
const active: SpacePersonRuleDto = {
  state: SpacePersonState.Active,
  revision: 'v1',
  mode: SpacePersonMode.Review,
  profile,
  enabledAt: '2026-01-02T03:04:05.000Z',
  pendingCount: 2,
};
const off: SpacePersonRuleDto = {
  state: SpacePersonState.Off,
  mode: SpacePersonMode.Review,
  profile: null,
  revision: null,
  enabledAt: null,
  pendingCount: 0,
};
const automatic: SpacePersonRuleDto = { ...active, mode: SpacePersonMode.Automatic, pendingCount: 0 };
const items = ['first', 'second'].map((assetId) => ({
  assetId,
  faceId: 'face-' + assetId,
  faceUpdateId: 'update-' + assetId,
}));
const button = (name: string) => page.getByRole('button', { name, exact: true });
const radio = (name: string) => page.getByRole('radio', { name });

const open = async (data: MockData, recognition = true) => {
  authManager.setUser(data.user);
  authManager.setPreferences(data.getPreferences());
  data.serverFeatures.spacePersonAutoAdd = true;
  data.serverFeatures.facialRecognition = recognition;
  await featureFlagsManager.init();
  const onClose = vi.fn();
  await render(PersonRuleModal, {
    scope: { userId: data.user.id, spaceId: space.spaceId },
    spaceName: space.spaceName,
    canEdit: space.canEdit,
    onClose,
  });
  return onClose;
};

test('only shows the auto-add button with server support and permission to add photos', async ({ api, data }) => {
  data.serverFeatures.spacePersonAutoAdd = false;
  await featureFlagsManager.init();
  const props = { component: PersonRuleOption, componentProps: space };
  const component = await render(TestWrapper as Component<typeof props>, props);
  await expect.element(button('space_auto_add')).not.toBeInTheDocument();
  await component.rerender({ ...props, componentProps: { ...space, canEdit: () => false } });
  data.serverFeatures.spacePersonAutoAdd = true;
  await featureFlagsManager.init();
  await expect.element(button('space_auto_add')).not.toBeInTheDocument();
  await component.rerender(props);
  await expect.element(button('space_auto_add')).toBeVisible();
  expect(api.getSpacePersonRule.calls).toHaveLength(0);
});

test.for([false, true])(
  'enables automatic sharing in one request without selecting photos, includeExisting=%s',
  async (includeExisting, { api, data, settle }) => {
    let rule: SpacePersonRuleDto = { ...off, supportsIncludeExisting: true };
    api.on({
      getSpacePersonRule: () => ({ json: rule }),
      listSpacePersonProfiles: () => ({ json: { items: [profile], nextCursor: null } }),
      setSpacePersonRule: () => {
        rule = { ...automatic, supportsIncludeExisting: true };
        return { json: rule };
      },
    });

    await open(data);
    await button(profile.name).click();
    await expect.element(radio('space_auto_add_new')).toBeChecked();
    await expect.element(radio('space_auto_add_all')).not.toBeChecked();
    await expect.element(radio('space_auto_add_review')).not.toBeInTheDocument();
    if (includeExisting) {
      await radio('space_auto_add_all').click();
      await expect.element(radio('space_auto_add_new')).not.toBeChecked();
    }
    await expect.element(page.getByText('space_auto_add_warning')).toBeVisible();
    expect(api.setSpacePersonRule.calls).toHaveLength(0);
    await button('enable').click();
    await settle();
    expect(api.setSpacePersonRule.calls).toHaveLength(1);
    expect(api.setSpacePersonRule).toHaveBeenCalledWith({
      params: { spaceId: 'space' },
      body: { expectedRevision: null, state: 'active', mode: 'automatic', personGroupId: 'profile', includeExisting },
    });
    await expect.element(button('pause')).toBeVisible();
    await expect.element(button('space_auto_add_preview')).not.toBeInTheDocument();
    await expect.element(button('add_to_space')).not.toBeInTheDocument();
    expect(api.listSpacePersonMatches.calls).toHaveLength(0);
    expect(api.decideSpacePersonMatches.calls).toHaveLength(0);
  },
);

test.for([true, false])(
  'refreshes the space after closing the dialog only for a completed import, includeExisting=%s',
  async (includeExisting, { api, data }) => {
    let rule: SpacePersonRuleDto = { ...off, supportsIncludeExisting: true };
    const progress: number[] = [];
    api.on({
      getSpacePersonRule: ({ params }) => {
        if (params.spaceId !== space.spaceId) {
          return { json: off };
        }
        if (rule.existingRemaining !== undefined) {
          progress.push(rule.existingRemaining);
        }
        return { json: rule };
      },
      listSpacePersonProfiles: () => ({ json: { items: [profile], nextCursor: null } }),
      setSpacePersonRule: () => {
        rule = { ...automatic, supportsIncludeExisting: true, existingRemaining: includeExisting ? 2 : 0 };
        return { json: rule };
      },
    });
    authManager.setUser(data.user);
    authManager.setPreferences(data.getPreferences());
    data.serverFeatures.spacePersonAutoAdd = true;
    data.serverFeatures.facialRecognition = true;
    await featureFlagsManager.init();
    const props = { component: PersonRuleOption, componentProps: space };
    await render(TestWrapper as Component<typeof props>, props);
    await button('space_auto_add').click();
    await button(profile.name).click();
    if (includeExisting) {
      await radio('space_auto_add_all').click();
    }

    const emit = vi.spyOn(eventManager, 'emit');
    const refreshes = () => emit.mock.calls.filter(([event]) => event === 'SpaceAddAssets');
    vi.useFakeTimers({ toFake: ['setTimeout', 'clearTimeout', 'setInterval', 'clearInterval', 'Date'] });
    try {
      await button('enable').click();
      await vi.advanceTimersByTimeAsync(500);
      expect(api.setSpacePersonRule).toHaveBeenCalled();
      await expect.element(button('pause')).toBeVisible();
      await userEvent.keyboard('{Escape}');
      await vi.advanceTimersByTimeAsync(10_000);
      await expect.element(button('pause')).not.toBeInTheDocument();
      await expect.element(button('space_auto_add')).toBeVisible();
      expect(refreshes()).toHaveLength(0);

      rule = { ...rule, existingRemaining: 0 };
      await vi.advanceTimersByTimeAsync(30_000);
      if (includeExisting) {
        expect(progress).toContain(2);
        expect(progress).toContain(0);
      }
      const payload = { spaceId: space.spaceId, assetIds: [], hiddenFromMyTimeline: false };
      expect(refreshes()).toEqual(includeExisting ? [['SpaceAddAssets', payload]] : []);
    } finally {
      vi.useRealTimers();
      emit.mockRestore();
    }
  },
);

test('omits the new option and request field when the server does not advertise support', async ({
  api,
  data,
  settle,
}) => {
  let rule = off;
  api.on({
    getSpacePersonRule: () => ({ json: rule }),
    listSpacePersonProfiles: () => ({ json: { items: [profile], nextCursor: null } }),
    setSpacePersonRule: () => {
      rule = automatic;
      return { json: rule };
    },
  });

  await open(data);
  await button(profile.name).click();
  await expect.element(radio('space_auto_add_all')).not.toBeInTheDocument();
  await button('enable').click();
  await settle();
  expect(api.setSpacePersonRule).toHaveBeenCalledWith({
    params: { spaceId: 'space' },
    body: { expectedRevision: null, state: 'active', mode: 'automatic', personGroupId: 'profile' },
  });
  expect(api.setSpacePersonRule.calls[0].body).not.toHaveProperty('includeExisting');
  expect(api.listSpacePersonMatches.calls).toHaveLength(0);
});

test('requires confirmation to delete an automatic rule', async ({ api, data, settle }) => {
  let rule = automatic;
  api.on({
    getSpacePersonRule: () => ({ json: rule }),
    listSpacePersonProfiles: () => ({ json: { items: [profile], nextCursor: null } }),
    deleteSpacePersonRule: () => {
      rule = off;
      return { status: 200, json: rule };
    },
  });
  await open(data);
  await button('space_auto_add_delete').click();
  await button('cancel').click();
  await settle();
  expect(api.deleteSpacePersonRule.calls).toHaveLength(0);
  await button('space_auto_add_delete').click();
  await button('confirm').click();
  await settle();
  expect(api.deleteSpacePersonRule).toHaveBeenCalledWith({
    params: { spaceId: 'space' },
    body: { expectedRevision: 'v1' },
  });
  expect(api.listSpacePersonMatches.calls).toHaveLength(0);
});

test('clears selection on switching legacy review lists and reports individual failures', async ({
  api,
  data,
  settle,
}) => {
  api.on({
    getSpacePersonRule: () => ({ json: active }),
    listSpacePersonMatches: () => ({ json: { revision: 'v1', items, nextCursor: null } }),
    decideSpacePersonMatches: () => ({
      json: {
        items: [
          { assetId: 'first', result: SpacePersonResult.Published },
          { assetId: 'second', result: SpacePersonResult.Stale },
        ],
      },
    }),
  });

  await open(data);
  await button('image 1').click();
  await button('space_auto_add_preview').click();
  await expect.element(button('add_to_space')).toBeDisabled();
  await button('image 1').click();
  await button('image 2').click();
  await button('add_to_space').click();
  await settle();
  expect(api.decideSpacePersonMatches).toHaveBeenCalledWith({
    params: { spaceId: 'space' },
    body: { expectedRevision: 'v1', source: 'preview', action: 'approve', items },
  });
  await expect.element(page.getByRole('alert')).toHaveTextContent('space_auto_add_partial');
  await expect.element(button('add_to_space')).toBeDisabled();
});

test('drops stale selections on a conflicting revision and shows the new paused state', async ({
  api,
  data,
  settle,
}) => {
  let rule = active;
  api.on({
    getSpacePersonRule: () => ({ json: rule }),
    listSpacePersonMatches: () => ({ json: { revision: 'v1', items, nextCursor: null } }),
    decideSpacePersonMatches: () => {
      rule = { ...active, state: SpacePersonState.Paused, revision: 'v2' };
      return { status: 409, json: { message: 'Changed' } };
    },
  });
  await open(data);
  await button('image 2').click();
  await button('decline').click();
  await settle();
  expect(api.decideSpacePersonMatches).toHaveBeenCalledWith({
    params: { spaceId: 'space' },
    body: { expectedRevision: 'v1', source: 'pending', action: 'reject', items: [items[1]] },
  });
  await expect.element(button('resume')).toBeVisible();
  await expect.element(button('image 2')).not.toBeInTheDocument();
});

test('keeps existing matches visible but disallows automatic activation without recognition', async ({ api, data }) => {
  api.on({
    getSpacePersonRule: () => ({ json: active }),
    listSpacePersonProfiles: () => ({ json: { items: [profile], nextCursor: null } }),
    listSpacePersonMatches: () => ({ json: { revision: 'v1', items, nextCursor: null } }),
  });
  const close = await open(data, false);
  await expect.element(button('image 1')).toBeVisible();
  await expect.element(button('pause')).toBeEnabled();
  await button('edit').click();
  await expect.element(button('save')).toBeDisabled();
  expect(api.setSpacePersonRule.calls).toHaveLength(0);
  queryClient.removeQueries({ queryKey: getMyUserQuery().queryKey, exact: true });
  await expect.poll(() => close.mock.calls.length).toBe(1);
});

test('hides private cards immediately when the account changes', async ({ api, data }) => {
  api.on({
    getSpacePersonRule: () => ({ json: active }),
    listSpacePersonMatches: () => ({ json: { revision: 'v1', items, nextCursor: null } }),
  });

  const close = await open(data);
  await button('image 1').click();
  authManager.setUser({ ...data.user, id: 'other' });
  await expect.element(button('image 1')).not.toBeInTheDocument();
  await expect.element(page.getByText(profile.name)).not.toBeInTheDocument();
  expect(close).toHaveBeenCalledOnce();
  expect(api.decideSpacePersonMatches.calls).toHaveLength(0);
});

test('keeps approval and rejection reachable on a narrow phone', async ({ api, data }) => {
  await page.viewport(375, 667);
  try {
    api.on({
      getSpacePersonRule: () => ({ json: active }),
      listSpacePersonMatches: () => ({ json: { revision: 'v1', items, nextCursor: null } }),
    });
    await open(data);
    await button('image 1').click();
    for (const action of ['decline', 'add_to_space']) {
      const control = button(action);
      await expect.element(control).toBeEnabled();
      const bounds = control.element().getBoundingClientRect();
      expect(bounds.left).toBeGreaterThanOrEqual(0);
      expect(bounds.right).toBeLessThanOrEqual(375);
    }
  } finally {
    await page.viewport(1280, 720);
  }
});

test('requires consent to resume and never repeats the existing library import on resume', async ({
  api,
  data,
  settle,
}) => {
  let rule: SpacePersonRuleDto = { ...automatic, supportsIncludeExisting: true, state: SpacePersonState.Paused };
  api.on({
    getSpacePersonRule: () => ({ json: rule }),
    setSpacePersonRule: () => {
      rule = { ...rule, revision: 'v2', state: SpacePersonState.Active };
      return { json: rule };
    },
    pauseSpacePersonRule: () => {
      rule = { ...rule, revision: 'v3', state: SpacePersonState.Paused };
      return { json: rule };
    },
  });

  await open(data);
  await button('resume').click();
  await button('cancel').click();
  await settle();
  expect(api.setSpacePersonRule.calls).toHaveLength(0);
  await button('resume').click();
  await button('confirm').click();
  await settle();
  expect(api.setSpacePersonRule).toHaveBeenCalledWith({
    params: { spaceId: 'space' },
    body: {
      expectedRevision: 'v1',
      state: 'active',
      mode: 'automatic',
      personGroupId: 'profile',
      includeExisting: false,
    },
  });
  expect(api.listSpacePersonMatches.calls).toHaveLength(0);
  await button('pause').click();
  await settle();
  expect(api.pauseSpacePersonRule).toHaveBeenCalledWith({
    params: { spaceId: 'space' },
    body: { expectedRevision: 'v2' },
  });
  await expect.element(button('image 1')).not.toBeInTheDocument();
  await expect.element(button('resume')).toBeVisible();
});

test('removes private cards after the server revokes membership', async ({ api, data, settle }) => {
  api.on({
    getSpacePersonRule: () => ({ json: active }),
    listSpacePersonMatches: () => ({ json: { revision: 'v1', items, nextCursor: null } }),
  });
  await open(data);
  await button('image 1').click();
  api.on({
    getSpacePersonRule: () => ({ status: 403, json: { message: 'Access denied' } }),
    listSpacePersonMatches: () => ({ status: 403, json: { message: 'Access denied' } }),
  });
  await button('refresh').click();
  await settle();
  await expect.element(button('add_to_space')).not.toBeInTheDocument();
  await expect.element(page.getByText(profile.name)).not.toBeInTheDocument();
  expect(api.decideSpacePersonMatches.calls).toHaveLength(0);
});
