import { shortcuts, type ShortcutOptions } from '@immich/ui';
import type { Attachment } from 'svelte/attachments';

/** `shortcuts` on `<svelte:document>`: it only listens for keys, but `@immich/ui` types it for elements and the window. */
export const documentShortcuts = (options: ShortcutOptions[]) => shortcuts(options) as unknown as Attachment<Document>;
