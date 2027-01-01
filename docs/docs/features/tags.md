# Tags

Gallery supports hierarchical tags, with the ability to read existing tags from the XMP `TagsList` field and IPTC `Keywords` field. Any changes to tags made through Gallery are also written back to a [sidecar](/features/xmp-sidecars) file. You can re-run the metadata extraction jobs for all assets to import your existing tags.

## Enable tags feature

You can enable this feature from the `Account Settings > Features > Tags`.

<img src={require('./img/tag-enable.webp').default} width="50%" title='Tag view enable' />

## Creating tags

Tags can be created and added to a photo or a video by clicking on the `Add tag` button at the bottom of the info panel.

<img src={require('./img/tag-creation.webp').default} width="40%" title='Tag creation' />

The tag prompt will appear, and you find and select a tag, or type in a new tag to create it.

<img src={require('./img/tag-form.webp').default} width="40%" title='Tag form' />

## Viewing tags

You can navigate to the `Tags` view from the side navigation bar or by clicking on the tag in the info panel.

<img src={require('./img/tag-view.webp').default} width="80%" title='Tag view' />

In the iPhone and Android apps, **Collections** shows your tags once you have any and the feature is on, those with the most photos
first. **All** opens the Tags page:

- Every tag has a cover and a count. **Search** finds a tag at any level.
- A tag with others inside it, such as `Trips` with `Trips/Ski`, opens that level. Its first row, **All photos**, shows the photos of
  the tag and of the tags inside it.
- Any other tag opens its photos, which you can search, select and share as in any other list.

A tag in a photo's details opens its photos too. Without the server, the apps show what they read last. Creating, renaming and deleting
tags is done on the web.

## Editing tags

Tags can be edited for one or more photos by selecting the photos desired, and then clicking `Add/Edit tags` from the kebab (⋮) dropdown menu.

<img src={require('./img/tag-edit-menu.webp').default} width="80%" title='Tag edit menu' />

Tags that have already been added to the photos selected will appear in the prompt. Any tags that are present on some of the selected photos (but not all of them) will appear darker to differentiate them. They can be selected from the dropdown menu to add them to the remaining photos.

<img src={require('./img/tag-edit.webp').default} width="80%" title='Tag edit menu' />
