# Family Trees

A family tree connects the people in your photos with the relatives who came before them. People in a tree can be linked to a person in your photos, or entered by name alone, so a tree can reach back before there were cameras.

You can have as many trees as you like, keep each one to yourself, or share it with other users and into [Shared Spaces](shared-spaces.md).

## Start a tree

1. Open **Family trees** in the sidebar and choose **New tree**.
2. Give it a name. Only you can see it until you choose **Share** on the tree's page. A tree you create on a space's **Family trees** tab is shared with that space.
3. Drag someone from the **People** list onto the board, choose **Start with me**, or add **Someone without photos** by name.

## Connect people

Drag a person from the list, or someone already on the board, over another person. Where you let go decides the relationship:

| Release              | Result  |
| -------------------- | ------- |
| On the person        | Partner |
| Above                | Parent  |
| Below                | Child   |
| To the left or right | Sibling |

A sentence at the pointer says what will happen before you let go, and says why when it is not possible, for example because someone would become their own ancestor. You can also select a person and use **Parent**, **Partner**, **Child** and **Sibling**. The tree arranges itself.

- **More than two parents.** Two parents are drawn with a full line. Any further parent is drawn dashed, and can be marked as birth, adoptive, foster, step-parent or guardian. Choose **Draw under** in the details to change which two are drawn.
- **Separation and remarriage.** A person can have several partners. Select the line between two people to set from when until when, and whether they married, separated or divorced.
- **Both sides of a family.** The families of both partners are drawn. To hide one, select the person who married in and choose **Hide … family** in the details. Only your own view changes.
- **Names from your photos.** Someone linked before they had a name shows the name you give them later in your photos. Only viewers who can already see that person see it, until an editor chooses **Use … in the tree**. A name already in the tree stays as it is.
- **Unknown.** A dashed circle keeps the place of someone you have not named. Type a name, or drag a person onto it.

## Repair and undo

Select the line above a child to see the parents and remove one, or drag the child onto other parents to move them. **Undo** (<kbd>Ctrl</kbd>/<kbd>⌘</kbd> + <kbd>Z</kbd>) takes back your changes in this session, one by one. An undo is refused when somebody has changed the same thing since.

If the person you remove joins two parts of the tree, you choose between keeping their place as unknown and separating the branches.

## The same person in two trees

When you add someone who is in another tree you can edit, choose:

- **Copy** to start from their name, dates, portrait and photos, and keep the two separate afterwards.
- **Link** to keep name, dates, portrait and photos in step. Editors of either tree can then change those four. Notes and relationships always stay separate. A link works only while the person who made it can edit both trees.

## Sharing

| Permission                     | Owner | Editor | Viewer |
| ------------------------------ | ----- | ------ | ------ |
| Open the tree                  | Yes   | Yes    | Yes    |
| Add, change and connect people | Yes   | Yes    | No     |
| Set portraits, link photos     | Yes   | Yes    | No     |
| Choose where the tree opens    | Yes   | Yes    | No     |
| Rename the tree                | Yes   | No     | No     |
| Share, link into a space       | Yes   | No     | No     |
| Unlink from a space            | Yes   | [^1]   | No     |
| Delete the tree                | Yes   | No     | No     |
| Leave a tree shared with you   | No    | Yes    | Yes    |

[^1]: An Owner or Editor of a space can unlink any tree from that space. The tree itself is kept.

In a space, the space's Owners and Editors edit a linked tree and its Viewers open it read-only. To link a tree into a space you have to own the tree and be an Owner or Editor of the space.

:::warning What sharing a tree shows
Everyone a tree is shared with sees all names, dates, notes, portraits and relationships in it. Sharing never gives access to photos: a person's photos and face appear only to viewers who already have access to them, and everyone else sees initials. A **portrait** you upload to a tree is part of the tree, so everyone who can open it sees it.
:::

Server administrators have no special access to trees. Trees cannot be opened through shared links, only API keys with all permissions can use them, and they are not part of the mobile app.

When an account is deleted, its trees pass to someone who could already edit them: an owner of a linked space, then an editor of one, then someone the tree was shared with as an editor. A tree nobody else could edit is deleted.

## Turn it off

Administrators can turn family trees off under **Administration → Settings → Server → Family trees**. The pages and tabs are hidden and the data is kept.

Going back to a release before family trees removes all trees, and so does [switching back](/guides/switch-back-to-immich).
