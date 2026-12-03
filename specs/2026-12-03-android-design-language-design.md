# Native Android app: design language

The rules every screen of `gallery-android` follows for colour, buttons, headers, modals, messages, shapes and type, and the shared
parts in `ui/design` that carry them. Screens call those parts; they do not build their own.

## Why

An audit on 2026-12-03 read every screen. The shared parts in `ui/design` existed, but most screens built their own copies, which
had drifted:

- delete and remove were styled six ways (solid red, red outline, red text, neutral menu item, neutral icon, neutral dialog button),
  and the shared confirmation had no destructive form, so "Delete permanently" was a neutral button;
- Cleanup's Keep and Favourite were fixed greens and reds that ignored the theme and dark mode;
- the main action came in six forms, among them two competing shared buttons (52 and 56 dp);
- about ten page headers, with four title sizes, two heights and three back buttons;
- choosing an album or space opened a sheet, a dialog list, a dialog without buttons or a full-screen dialog;
- about eight empty and error designs, four toasts, over twenty corner radii and hand-set font sizes;
- the timeline's date chips stayed white in dark mode.

The owner asked for one design language and for the app to stay consistent with it.

## Decisions

Owner, 2026-12-03: **one header, the large title, on every page**; **red wherever an action removes something**. The rest is the
proposal the owner accepted with those two answers.

## Colour

- Screens use the theme's roles only (`MaterialTheme.colorScheme`, plus `good` and `caution` in `theme/Tones.kt`). No `Color(0x…)`
  outside `ui/design`.
- **Primary**: the one main action of a screen, selection, focus.
- **Error (red)**: an action that removes something (delete, remove, empty, leave, reset), and errors. Not sign out.
- **Good, caution**: status only (backed up, needs a look). Never a button colour except Cleanup's Keep.
- **Over photos** (viewer, memories, editor, slideshow): one palette in `ui/design`, `OnPhoto` (scrim, content, the toast
  surface), the same in light and dark. With `Brand` below, the only places fixed colours are allowed.
- **The brand's page** (sign-in, `specs/2026-12-03-android-sign-in-intro-design.md`): `Brand` beside `OnPhoto`, dark in every
  theme (`BrandTheme`), its `MainButton` ivory through `colors = Brand.button`.
- Cleanup: Keep is `good`, Trash is `error`, Favourite is `primary`.
- Timeline date chips use `surfaceContainerHigh` and `onSurface`, so they follow dark mode.

## Buttons

| Role | Part | Look |
| --- | --- | --- |
| Main action, one per screen | `MainButton` | filled primary, full width, 52 dp, busy spinner |
| Second choice beside it | `SecondButton` | tonal (secondary container), same size |
| Cancel, skip, quiet links | `QuietButton` | text button |
| Final destructive action | `DangerButton` | error container with on-error-container text, full width, 52 dp |
| Destructive in a menu, sheet or row | `danger = true` | error-coloured text and icon, last, after a divider |
| Icon actions in headers and over photos | `RoundButton` | 48 dp circle, focus ring, press feedback; `tint`, `enabled` |

- Full-width buttons sit at the bottom of a form or step, main first, then the second choice, then the quiet one.
- Labels are verbs that say what happens ("Delete 12 photos", "Add to album"), never "OK" or "Confirm".
- Retry is a `SecondButton` everywhere.

## Headers

- Every page uses `LargePage`: the large bold title the content scrolls under, `RoundButton` back at the start, actions at the
  end. Settings sub-pages, forms and pickers too. `PageBar` goes.
- `FormPage` keeps its readable column and takes `LargePage`'s header.
- Full-screen chrome over photos (viewer, editor, memories player) is not a page: it uses `RoundButton`s on the `OnPhoto` palette,
  back arrow at the start. Close (X) only for the editor, which discards.

## Modals

- **Dialog** (`Confirm`): only to confirm something. Always a title, then text, `Cancel` at the start and the action verb at the
  end. `Confirm(danger = true)` makes the verb red. A third choice (for example "Discard" when closing an editor) goes at the start.
- **Sheet** (`Sheet`): every bottom sheet. Drag handle, a `titleLarge` title, 24 dp sides, rows in a `Group`.
- **Choosing from a list** (albums, spaces, people, a sort order): always a `Sheet`, never a dialog.
- **Full screen**: only for work with several steps (the user picker, the editor).

## Messages

- **Empty or failed page** (`EmptyState`): icon, title, one line of text, at most one button (`SecondButton`; Retry when it
  failed).
- **Inline error** (`Problem`): red text under what it is about, read aloud.
- **Banner** (`Notice`): offline, read-only, something to know first.
- **Toast** (`Toast`, one shared host): what just happened, with Undo when it can be undone. Over photos it takes `OnPhoto`.
- **Loading**: a skeleton where the shape is known, otherwise one 32 dp spinner centred.

## Shapes, type, spacing

- Corners come from `MaterialTheme.shapes`: small 8 (chips, thumbnails, fields), medium 16 (cards, tiles), large 28 (groups,
  sheets, dialogs, big buttons' containers), and `CircleShape` for pills and round buttons. No `RoundedCornerShape(n.dp)` outside
  `ui/design`.
- Text styles come from `MaterialTheme.typography` (`GalleryTypography`). No `fontSize =` outside `ui/design`.
- Page sides 24 dp (16 on phones narrower than 360 dp), 16 dp between blocks, `GroupHeading` above each `Group`.
- Rows are `ActionRow`, `SwitchRow` and `LibraryRow`; settings use them too.

## Keeping it

A test in `ui/design` reads every `feature/*/src/main` and `ui/*/src/main` outside `ui/design` and fails on `Color(0x`,
`RoundedCornerShape(` with a number, `fontSize =`, and direct `AlertDialog(`, `Dialog(`, `ModalBottomSheet(`, `Button(`,
`OutlinedButton(`, `FilledTonalButton(`, `TextButton(`. It holds a list of the files still waiting to move over, which may only
shrink; a new file is held to the rules at once. A real exception is written beside the line as `// design: <reason>`.

## What each pairing sees

Look only: no server or sync change, so every server version sees the same app.
