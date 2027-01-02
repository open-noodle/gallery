# Private mode

Private mode hides photos you mark **private** until you unlock them with your PIN. A private photo keeps its place in your timeline, albums, memories, people and map, but Gallery leaves it out of everything it shows you while you are locked, which is the default. Nobody else ever sees it: not partners, members of a shared space or album, people with a share link, or other users, whether you are unlocked or not.

Private mode is off by default. Until you turn it on, Gallery shows no private button, badge or menu entry.

## Private mode or the Locked Folder?

|                                     | Private mode                                    | [Locked Folder](./locked-folder.md) |
| ----------------------------------- | ----------------------------------------------- | ----------------------------------- |
| Where the photo is while you unlock | In your timeline, albums, memories and map      | Only in the Locked Folder           |
| Albums and spaces                   | Stays in them, shown only to you                | Leaves every album and space        |
| Unlocking                           | 5 minutes, 15 minutes, 1 hour or until you lock | 15 minutes                          |

Neither is encryption: the files and the database are as readable as before. For photos that should never appear in your timeline, use the Locked Folder.

## Turning it on

Open **Account Settings → Private mode** and turn it on. Private mode uses your Locked Folder PIN; if you have none, Gallery asks you to create one. Choose how long an unlock lasts under **Unlock for**; changing it asks for your PIN. An administrator can limit the longest choice, and lowering that limit also shortens unlocks already running.

## Marking photos

Select one or more photos, open the menu and choose **Mark as private**. While you are locked, the photos leave the view at once; **Undo** puts them back. While you are unlocked, they stay and show a small **Private** badge. Only the owner of a photo can mark it, and a Live Photo's video goes with it.

To unmark, unlock, open the photo or select photos, and choose **Mark as not private**. In **Account settings → Private mode**, the count of your private photos has a **Show** link, which opens a page of just your private photos: there you can select them all and mark them as not private.

## Unlocking

Choose **Show private photos** in the account menu and enter your PIN. The unlock lasts for the time you chose, in that browser only, and an open lock in the top bar shows that private photos are visible, in a ring that empties as the time runs out. Click it, or choose **Hide private photos**, to lock again at once. Signing out, changing your password and changing or resetting your PIN also lock it. Someone who knows your password can reset your PIN and so unlock your private photos, and so can a server admin, who can set your password and PIN. The Locked Folder works the same way.

Share links, API keys and other people never see private photos. When you share an album or a selection that holds private photos, with a link or with other users, Gallery tells you how many of them won't be shown.

## Turning it off

Private mode can only be turned off when no photo is private. The settings page offers to mark them all as not private or to move them all to the Locked Folder first.

## The mobile apps

The Gallery and stock upstream mobile apps do not show private photos yet, not even unlocked, and they offer no way to mark them. On your own phone, a private photo that is still in the phone's camera roll shows on the device folder pages, because those list the phone's own files; Gallery serves no picture or details for it while you are locked. In stock upstream apps and older Gallery apps, a private photo in the trash shows in the Trash, without a picture. Free up space treats private photos like any other backed-up photo.
