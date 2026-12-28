# One library, several logins

Two or more people can use one library, each signing in with their own email and password. Everyone sees the same photos, albums and people, and Gallery records who added each photo.

This is different from [partner sharing](docs/features/partner-sharing.md) and [Spaces](docs/features/shared-spaces.md), which show photos from one library to someone who has their own.

## What is shared

Everything in the library: photos, albums, people, tags, memories, shared links, favorites, the archive and the trash. When one person deletes a photo or marks it as a favorite, that is so for everyone. New uploads count towards the storage quota of the library's owner.

These stay personal:

- Email, password, PIN code, devices and API keys
- Administrator rights: someone who works in an administrator's library does not become one
- Language, theme, preferences and notifications

The locked folder belongs to the library's owner. Others cannot open it or add to it.

## Setting it up

You need to be an administrator.

1. Create an account for the other person, if they do not have one. It must have no photos of its own, including in the trash. Two people who both already have photos cannot be joined yet.
2. Open **Administration → Users**, choose that account and find **Library**.
3. Choose whose library the account will work in and select **Work in this library**.

The account is signed out everywhere. From the next sign-in, on the web and in the mobile apps, it works in the shared library.

Albums and Spaces of the account's own, and anything shared with it, are out of reach while it works in the shared library. They come back when it returns to its own.

To undo this, choose **Return to its own library** on the same page. What the person added stays in the shared library.

Deleting the owner's account does the same for everyone who works in its library. If you restore the owner, add them again on the same page.

:::note
Someone who works in your library can delete all of it. Only add people you trust with that.
:::

## Sharing with someone who works in a shared library

Share with the owner of the library: everyone who works in it sees the album or Space. The others are not listed when you choose people to share with. Only the owner can add or remove [partners](docs/features/partner-sharing.md).

## Who added a photo

Open a photo's info panel on the web to see **Added by**. The filter panel has the same choice, so you can show only what one person added.

Uploads are recorded for the account that signed in, or that an API key belongs to. The [Google Photos import](docs/features/google-photos-import.md) lets you choose the person, for when you import someone else's export.
