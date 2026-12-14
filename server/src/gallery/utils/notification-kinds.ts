/**
The server-sourced notification kinds and their settings (specs/2026-12-14-mobile-notifications-design.md, "Server
storage"). A kind's setting is stored in `notification_preference` only when the user picked something other than its
default, so adding a kind is an entry here, not a migration. Phone-only kinds (backup) are not listed: the phones keep
those settings themselves.

A leaf module: it imports nothing, so producers and the settings service can both read it.
*/
export type NotificationKindEntry = {
  kind: string;
  allowedValues: readonly string[];
  default: string;
};

export const NotificationKind = {
  SpaceNewAssets: 'spaceNewAssets',
  SpaceInvite: 'spaceInvite',
  Memory: 'memory',
  Cleanup: 'cleanup',
} as const;
export type NotificationKind = (typeof NotificationKind)[keyof typeof NotificationKind];

// The order is the order GET /gallery/notifications/preferences lists them in.
export const NOTIFICATION_KINDS: readonly NotificationKindEntry[] = [
  { kind: NotificationKind.SpaceNewAssets, allowedValues: ['on', 'off'], default: 'on' },
  { kind: NotificationKind.SpaceInvite, allowedValues: ['on', 'off'], default: 'on' },
  { kind: NotificationKind.Memory, allowedValues: ['daily', 'weekly', 'off'], default: 'weekly' },
  { kind: NotificationKind.Cleanup, allowedValues: ['on', 'off'], default: 'off' },
];

/** A device reported by check-in within this many days makes its user eligible for notifications. */
export const NOTIFICATION_ELIGIBILITY_DAYS = 30;

export const notificationKind = (kind: string): NotificationKindEntry | undefined =>
  NOTIFICATION_KINDS.find((entry) => entry.kind === kind);

/** The value a kind has for a user: the stored one if it is still allowed, otherwise the default. */
export const effectiveNotificationValue = (entry: NotificationKindEntry, stored: string | undefined): string =>
  stored !== undefined && entry.allowedValues.includes(stored) ? stored : entry.default;

export type ResolvedNotificationPreference = { kind: string; value: string; allowedValues: string[]; default: string };

/** Every registered kind with the user's value. Stored rows of kinds no longer registered are ignored. */
export const resolveNotificationPreferences = (
  stored: ReadonlyArray<{ kind: string; value: string }>,
): ResolvedNotificationPreference[] => {
  const byKind = new Map(stored.map((row) => [row.kind, row.value]));
  return NOTIFICATION_KINDS.map((entry) => ({
    kind: entry.kind,
    value: effectiveNotificationValue(entry, byKind.get(entry.kind)),
    allowedValues: [...entry.allowedValues],
    default: entry.default,
  }));
};

export type NotificationPreferencePatchPlan = {
  /** One message per rejected key; when any is present nothing may be written. */
  errors: string[];
  upserts: Array<{ kind: string; value: string }>;
  /** Kinds set back to their default: their stored row goes. */
  deletes: string[];
};

/** Validates a partial map of kind to value and splits it into rows to store and rows to delete. */
export const planNotificationPreferencePatch = (values: Record<string, string>): NotificationPreferencePatchPlan => {
  const plan: NotificationPreferencePatchPlan = { errors: [], upserts: [], deletes: [] };
  for (const [kind, value] of Object.entries(values)) {
    const entry = notificationKind(kind);
    if (!entry) {
      plan.errors.push(`${kind}: unknown notification kind`);
      continue;
    }
    if (!entry.allowedValues.includes(value)) {
      plan.errors.push(`${kind}: value must be one of ${entry.allowedValues.join(', ')}`);
      continue;
    }
    if (value === entry.default) {
      plan.deletes.push(kind);
    } else {
      plan.upserts.push({ kind, value });
    }
  }
  return plan;
};
