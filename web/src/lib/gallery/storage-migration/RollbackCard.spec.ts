import RollbackCard from '#lib/gallery/storage-migration/RollbackCard.svelte';
import type { ComponentProps } from 'svelte';
import { expect } from 'vitest';
import { render } from 'vitest-browser-svelte';
import { page, userEvent } from 'vitest/browser';

vi.mock('@immich/sdk', async (importOriginal) => ({
  ...(await importOriginal<object>()),
  isHttpError: (error: unknown) => typeof (error as { status?: unknown })?.status === 'number',
}));

const batchId = '3f8a6c1e-9b2d-4e7a-8c15-0d2f6b7a91e4';
const httpError = (status: number, message: string) => ({ status, data: { message } });

const toggle = () => page.getByRole('button', { name: /^admin.storage_migration_roll_back admin/ });
const input = () => page.getByLabelText('admin.storage_migration_batch_id');
const submit = () => page.getByRole('button', { name: 'admin.storage_migration_roll_back_action' });

const renderOpen = async (props: Partial<ComponentProps<typeof RollbackCard>> = {}) => {
  const onRollback = vi.fn();
  await render(RollbackCard, { onRollback, ...props });
  await toggle().click();
  return { onRollback };
};

describe('RollbackCard', () => {
  it('shows its form and the warning only when it is opened', async () => {
    await render(RollbackCard, { onRollback: vi.fn() });
    await expect.element(toggle()).toHaveAttribute('aria-expanded', 'false');
    await expect.element(input()).not.toBeInTheDocument();

    await toggle().click();

    await expect.element(toggle()).toHaveAttribute('aria-expanded', 'true');
    await expect.element(input()).toBeVisible();
    await expect.element(page.getByText('admin.storage_migration_roll_back_warning', { exact: true })).toBeVisible();
  });

  it('rolls back the batch ID that was entered', async () => {
    const { onRollback } = await renderOpen();
    await expect.element(submit()).toBeDisabled();

    await userEvent.fill(input(), ' ');
    await expect.element(submit()).toBeDisabled();

    await userEvent.fill(input(), ` ${batchId} `);
    await submit().click();
    expect(onRollback).toHaveBeenCalledExactlyOnceWith(batchId);
  });

  it.each([{ rollingBack: true }, { disabled: true }])('cannot roll back with %o', async (props) => {
    await renderOpen(props);
    await userEvent.fill(input(), batchId);

    await expect.element(submit()).toBeDisabled();
  });

  it('says when no migration has the batch ID', async () => {
    await renderOpen({ isUnknown: true });

    await expect.element(page.getByText('admin.storage_migration_roll_back_unknown', { exact: true })).toBeVisible();
  });

  it('says why the server refused', async () => {
    await renderOpen({ error: httpError(400, 'Validation failed') });

    const alert = page.getByRole('alert');
    await expect.element(alert).toMatchTextContent('admin.storage_migration_roll_back_refused');
    await expect.element(alert).toMatchTextContent('Validation failed');
  });

  it.each([
    { reason: 'a proxy gave up first', error: httpError(504, 'Gateway Timeout'), message: 'Gateway Timeout' },
    { reason: 'the connection broke', error: new TypeError('Failed to fetch'), message: 'Failed to fetch' },
  ])('does not call the rollback failed when $reason', async ({ error, message }) => {
    await renderOpen({ error });

    const alert = page.getByRole('alert');
    await expect.element(alert).toMatchTextContent('admin.storage_migration_roll_back_unconfirmed');
    await expect.element(alert).toMatchTextContent(message);
  });
});
