# Partner sharing

Gallery allows you to share your library with other users. They can then view your library and download the assets. You can manage Partner Sharing from the [User Settings](docs/features/user-settings.md) page on the web.

Partner sharing includes:

- Access to all non-archived and trashed photos and videos.
- Access to all metadata, including GPS information.
- Access to share assets via shared links, albums, etc.

Partner sharing does _not_ include:

- Already existing partner albums
- If an asset is favorited
- People and facial recognition data

:::note

- Partner sharing is one-way. To view your partner's assets, they must also share them with you.
- Partner sharing may result in displaying duplicate assets on the main timeline, as duplicates are only detected on a per-user basis, unless an administrator turns on [skipping partner duplicates](#skipping-files-a-partner-already-shares).

:::

## Sharing with a partner

<img src={require('./img/partner-sharing-1.webp').default} width="70%" title='Add Partner 1' />

<img src={require('./img/partner-sharing-2.webp').default} width="70%" title='Add Partner 2' />

<img src={require('./img/partner-sharing-4.webp').default} width="70%" title='Add Partner 4' />

## Viewing partner assets

Access partner assets via the Sharing page.

<img src={require('./img/partner-sharing-3.webp').default} width="70%" title='Access to the Shared Library' />

## Timeline integration

Partner shared photos can be displayed in the main timeline. This feature can be enabled on a per-partner basis and can be viewed and updated on both the web and mobile app.

### Web

The option can be found at [`Account Settings > Partner Sharing > Show in timeline`](https://my.immich.app/user-settings?isOpen=partner-sharing)

<img src={require('./img/partner-sharing-5.webp').default} width="70%" title='Partner Sharing for the web interface' />

### Mobile app

From the partner’s view, toggle the button

<img src={require('./img/partner-sharing-6.webp').default} width="30%" title='Partner Sharing for the mobile app' />

<img src={require('./img/partner-sharing-8.webp').default} width="30%" title='Partner Sharing for the mobile app' />

## Skipping files a partner already shares

An administrator can turn on **Don't back up what a partner already shares** in [Server Settings](/administration/system-settings#server-settings) (`server.skipPartnerDuplicates`, off by default). Gallery then answers "duplicate" for a file that a partner already shows in your timeline, and stores no second copy.

It applies only when all of these are true:

- The partner's photo or video is in your timeline: **Show in timeline** is on for that partner, and they have not archived, locked, hidden or trashed it.
- The files are byte for byte the same.
- You have no copy of your own, not even in your trash.

:::warning

A skipped photo is **not a backup of your own**. It exists only in your partner's library until your phone uploads its own copy. If your partner trashes or deletes it, or stops sharing, the server accepts the file again, and your app uploads it the next time it checks. A file you no longer have on your phone cannot be uploaded again.

`immich upload --delete-duplicates` deletes local files that the server reports as duplicates, including files that only your partner's library holds. Do not use it with this setting on unless that is what you want.

:::

Which uploads are skipped:

- The Gallery native apps and the web uploader ask before they send, so they skip these files.
- The Gallery Flutter app, the Immich apps and any other upload sent without a checksum store a copy as before.
- The video of a Live Photo is never matched. An upload that sends the video before the photo can store the video although the photo is skipped.
- Albums and Spaces that your backup adds to receive your partner's photo instead of a copy of yours.
- The Gallery native apps keep counting skipped photos as "confirming" on the backup page, and **Check every photo** lists them as missing.

## Removing access

In order to remove a partner, you can go to `User > Account Settings > Sharing` and click on the X button.

<img src={require('./img/partner-sharing-7.webp').default} width="70%" title='Remove Partner' />
