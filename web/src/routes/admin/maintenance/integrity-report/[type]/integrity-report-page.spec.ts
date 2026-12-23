import { authManager } from '#lib/managers/auth-manager.svelte.ts';
import { Route } from '#lib/route.ts';
import { factory } from '#test/unit/factories.ts';
import { test } from '#test/unit/fixtures.ts';
import { IntegrityReport } from '@immich/sdk';
import { afterEach, expect } from 'vitest';
import Page from './+page.svelte';
import { load } from './+page.ts';

const reportType = IntegrityReport.MissingFile;

afterEach(() => {
  authManager.isDemo = false;
});

for (const isDemo of [false, true]) {
  // The CSV export and the file download are deliberately outside the demo preview allowlist, and delete is a write.
  test(`${isDemo ? 'hides the report actions from demo preview users' : 'keeps the report actions for real admins'}`, async ({
    data,
    router,
    render,
    app,
  }) => {
    data.user.isAdmin = !isDemo;
    authManager.isDemo = isDemo;
    const item = factory.integrityReportItem({ type: reportType });
    data.addIntegrityReportItems(item);
    await router.goto(Route.systemMaintenanceIntegrityReport({ reportType }), { type: reportType });
    await render(Page, load);

    await expect.element(app.admin.integrityReport.row(item.path)).toBeVisible();
    const controls = [app.admin.integrityReport.deleteAllButton, app.admin.integrityReport.rowMenuButton(item.path)];
    for (const control of controls) {
      await (isDemo ? expect.element(control).not.toBeInTheDocument() : expect.element(control).toBeVisible());
    }
  });
}
