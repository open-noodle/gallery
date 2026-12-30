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

## Editing tags

Tags can be edited for one or more photos by selecting the photos desired, and then clicking `Add/Edit tags` from the kebab (⋮) dropdown menu.

<img src={require('./img/tag-edit-menu.webp').default} width="80%" title='Tag edit menu' />

Tags that have already been added to the photos selected will appear in the prompt. Any tags that are present on some of the selected photos (but not all of them) will appear darker to differentiate them. They can be selected from the dropdown menu to add them to the remaining photos.

<img src={require('./img/tag-edit.webp').default} width="80%" title='Tag edit menu' />

## Tagging albums

Albums can have the same tags as your photos. Open an album and click `Add tag` under its name, then pick a tag or type in a new one. Click the cross on a tag to remove it.

- The `Tag` filter on the `Albums` page shows only the albums with that tag. A tag also finds the albums of the tags below it: `Trips` finds an album tagged `Trips/Ski`. The search on that page finds albums by tag name too.
- In the `Tags` view, a tag shows its albums above its photos.
- In the mobile apps, `Add tag` is in the album's menu, and your tags are in a row above the list of albums.

Tagging an album does not tag the photos in it. Your tags on an album are only visible to you, also when the album is shared.
