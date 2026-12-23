# Tags

Gallery supports hierarchical tags, with the ability to read existing tags from the XMP `TagsList` field and IPTC `Keywords` field. Any changes to tags made through Gallery are also written back to a [sidecar](/features/xmp-sidecars) file. You can re-run the metadata extraction jobs for all assets to import your existing tags.

## Enable tags feature

You can enable this feature from the [`Account Settings > Features > Tags`](https://my.immich.app/user-settings?isOpen=feature+tags).

<img src={require('./img/tag-enable.webp').default} width="50%" title='Tag view enable' />

## Creating tags

Tags can be created and added to a photo or a video by clicking on the `Add tag` button at the bottom of the info panel.

<img src={require('./img/tag-creation.webp').default} width="40%" title='Tag creation' />

The tag prompt will appear, and you find and select a tag, or type in a new tag to create it.

<img src={require('./img/tag-form.webp').default} width="40%" title='Tag form' />

In a [shared space](/features/shared-spaces), an Owner or Editor can also tag photos that other members added. The tag prompt lists each tag name once, including tags other members created. Picking one tags the photo with your own tag of the same name, which is created if you do not have it yet. Tags you put on a photo you do not own stay yours: they are not added to the owner's tags or written to the owner's sidecar file. You can remove your own tags from such a photo, and only your own. The `Tags` view lists each tag name once, with the photos you can see from everyone's tags of that name; you can rename, recolour or delete only your own tag.

## Viewing tags

You can navigate to the `Tags` view from the side navigation bar or by clicking on the tag in the info panel.

<img src={require('./img/tag-view.webp').default} width="80%" title='Tag view' />

## Editing tags

Tags can be edited for one or more photos by selecting the photos desired, and then clicking `Add/Edit tags` from the kebab (⋮) dropdown menu.

<img src={require('./img/tag-edit-menu.webp').default} width="80%" title='Tag edit menu' />

Tags that have already been added to the photos selected will appear in the prompt. Any tags that are present on some of the selected photos (but not all of them) will appear darker to differentiate them. They can be selected from the dropdown menu to add them to the remaining photos.

<img src={require('./img/tag-edit.webp').default} width="80%" title='Tag edit menu' />
