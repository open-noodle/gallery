# AI stars

An AI star marks a photo that an AI model picked, for example the best shots of a trip. It is separate from your favorites: a favorite is your own choice and only yours, while an AI star belongs to the photo and is the same for everyone who can see it.

Gallery does not pick photos itself. A script or a model of your choice does, and tells Gallery through the API.

## Seeing and finding them

Photos with an AI star show an orange four-pointed star on their thumbnail, next to the heart if they are also a favorite, and in the viewer.

The **AI stars** filter lists them. It is in the filter panel on the web and among the search filters in the iPhone, iPad and Android apps, also inside an album or a Space, and combines with every other filter. It appears only when a photo in the list you are looking at has an AI star.

Visitors of a shared link do not see AI stars.

## Setting them

`PUT /api/assets/ai-stars` sets or clears stars, with an API key that has the `asset.update` permission:

```bash
curl -X PUT "https://gallery.example.com/api/assets/ai-stars" \
  -H "x-api-key: YOUR_API_KEY" \
  -H "Content-Type: application/json" \
  -d '{"ids": ["ASSET_ID", "ANOTHER_ASSET_ID"], "isAiStarred": true}'
```

Send `false` to clear them. You can set stars on your own photos, and on photos in a Space where you are an owner or editor. If one of the photos is not yours to change, the request changes none of them.

Stars are kept in Gallery's database only. They are never written to your files or sidecars.

The apps get new stars with their next sync. A script should send only the photos whose star changed, not clear and set the whole library each time, because each star that is set or cleared syncs its photo again to every device that has it. After the update that brings AI stars, each app syncs its list of photos once more in full.
