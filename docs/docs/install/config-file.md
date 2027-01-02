---
sidebar_position: 100
---

# Config file

A config file can be provided as an alternative to the UI configuration.

The config file does not need to include all keys from the below example. Gallery builds its configuration in layers, and each layer overrides the ones before it, one property at a time:

1. Default values
2. Settings saved from the web UI (stored in the database)
3. The config file
4. [`IMMICH_CONFIG_*` environment variables](/install/environment-variables.md#system-config)

:::note Interaction with the web UI
A property set in the config file cannot be changed from the web UI. It is shown as locked, with a note that it is set via a config file. Every other property can still be edited and saved as usual.
:::

:::caution Changed in v4
Before v4, settings saved from the web UI were ignored while a config file was in use. They now apply to every property the config file does not set. If you used the web UI before switching to a config file, check the admin settings for old values, or set those properties in the config file.
:::

An invalid value in the config file stops the server from starting, and the error names the property:

```
Invalid config file immich-config.json:
  ffmpeg.crf=99: Too big: expected number to be <=51
```

### Step 1 - Create a new config file

In JSON format, create a new config file (e.g. `immich-config.json`) and put it in a location mounted in the container that can be accessed by Gallery.
YAML-formatted config files are also supported.
The default configuration looks like this:

<details>
<summary>immich-config.json</summary>

```json
{
  "backup": {
    "database": {
      "cronExpression": "0 02 * * *",
      "enabled": true,
      "keepLastAmount": 14,
      "s3": {
        "enabled": false
      }
    }
  },
  "classification": {
    "enabled": true,
    "categories": []
  },
  "ffmpeg": {
    "accel": "disabled",
    "accelDecode": true,
    "acceptedAudioCodecs": ["aac", "mp3", "opus"],
    "acceptedContainers": ["mov", "ogg", "webm"],
    "acceptedVideoCodecs": ["h264"],
    "bframes": -1,
    "cqMode": "auto",
    "crf": 23,
    "dataSaver": {
      "enabled": false,
      "maxBitrate": "1500k",
      "targetResolution": "720",
      "targetVideoCodec": "hevc"
    },
    "gopSize": 0,
    "maxBitrate": "0",
    "preferredHwDevice": "auto",
    "preset": "ultrafast",
    "refs": 0,
    "targetAudioCodec": "aac",
    "targetResolution": "720",
    "targetVideoCodec": "h264",
    "temporalAQ": false,
    "threads": 0,
    "tonemap": "hable",
    "transcode": "required",
    "twoPass": false
  },
  "image": {
    "colorspace": "p3",
    "extractEmbedded": false,
    "fullsize": {
      "effort": "medium",
      "enabled": false,
      "format": "jpeg",
      "quality": 80
    },
    "preview": {
      "effort": "medium",
      "format": "jpeg",
      "quality": 80,
      "size": 1440
    },
    "thumbnail": {
      "effort": "medium",
      "format": "webp",
      "quality": 80,
      "size": 360
    }
  },
  "job": {
    "backgroundTask": {
      "concurrency": 5
    },
    "classification": {
      "concurrency": 1
    },
    "faceDetection": {
      "concurrency": 2
    },
    "library": {
      "concurrency": 5
    },
    "metadataExtraction": {
      "concurrency": 5
    },
    "migration": {
      "concurrency": 5
    },
    "notifications": {
      "concurrency": 5
    },
    "ocr": {
      "concurrency": 1
    },
    "search": {
      "concurrency": 5
    },
    "sidecar": {
      "concurrency": 5
    },
    "smartSearch": {
      "concurrency": 2
    },
    "thumbnailGeneration": {
      "concurrency": 3
    },
    "videoConversion": {
      "concurrency": 1
    }
  },
  "library": {
    "scan": {
      "cronExpression": "0 0 * * *",
      "enabled": true
    },
    "watch": {
      "enabled": false
    }
  },
  "logging": {
    "enabled": true,
    "level": "log"
  },
  "machineLearning": {
    "availabilityChecks": {
      "enabled": true,
      "interval": 30000,
      "timeout": 2000
    },
    "clip": {
      "enabled": true,
      "modelName": "ViT-B-16-SigLIP2__webli",
      "maxDistance": 0
    },
    "duplicateDetection": {
      "enabled": true,
      "maxDistance": 0.01
    },
    "enabled": true,
    "facialRecognition": {
      "enabled": true,
      "maxDistance": 0.5,
      "minFaces": 3,
      "minScore": 0.7,
      "modelName": "buffalo_l",
      "suggestions": {
        "enabled": true,
        "maxDistance": 0.7
      }
    },
    "ocr": {
      "enabled": true,
      "maxResolution": 736,
      "minDetectionScore": 0.5,
      "minRecognitionScore": 0.8,
      "modelName": "PP-OCRv5_mobile"
    },
    "petDetection": {
      "enabled": false,
      "minScore": 0.3,
      "modelName": "rfdetr-nano",
      "video": {
        "enabled": false,
        "maxDistance": 0.55,
        "maxFrames": 900,
        "minSightings": 2,
        "sampleInterval": 2,
        "sceneDetection": true
      }
    },
    "petRecognition": {
      "enabled": false,
      "maxDistance": 0.55,
      "minFaces": 1,
      "modelName": "pet-recognition-base"
    },
    "spatialScene": {
      "enabled": false,
      "maxForegroundRatio": 0.75,
      "minBoundarySharpness": 0.03,
      "minEdgeDensity": 0.02,
      "minFaceHeight": 0.03,
      "minForegroundRatio": 0.01,
      "modelName": "depth-anything-v2-small",
      "offer": "suitable"
    },
    "urls": ["http://immich-machine-learning:3003"]
  },
  "map": {
    "darkStyle": "https://tiles.openfreemap.org/styles/dark",
    "enabled": true,
    "lightStyle": "https://tiles.openfreemap.org/styles/positron"
  },
  "memories": {
    "birthday": true,
    "personThrowbackDormancyMonths": 6,
    "recentTrips": true,
    "retentionDays": 365,
    "themeMaxDistance": 0.75,
    "types": {}
  },
  "metadata": {
    "faces": {
      "import": false
    }
  },
  "newVersionCheck": {
    "enabled": true
  },
  "nightlyTasks": {
    "clusterNewFaces": true,
    "databaseCleanup": true,
    "generateMemories": true,
    "missingThumbnails": true,
    "startTime": "00:00",
    "syncQuotaUsage": true
  },
  "notifications": {
    "apprise": {
      "configId": "",
      "enabled": false,
      "password": "",
      "timeout": 20,
      "url": "",
      "username": ""
    },
    "smtp": {
      "enabled": false,
      "from": "",
      "replyTo": "",
      "transport": {
        "host": "",
        "ignoreCert": false,
        "password": "",
        "port": 587,
        "secure": false,
        "username": ""
      }
    }
  },
  "oauth": {
    "autoLaunch": false,
    "autoRegister": true,
    "buttonText": "Login with OAuth",
    "clientId": "",
    "clientSecret": "",
    "defaultStorageQuota": null,
    "enabled": false,
    "issuerUrl": "",
    "endSessionEndpoint": "",
    "mobileOverrideEnabled": false,
    "mobileRedirectUri": "",
    "profileSigningAlgorithm": "none",
    "roleClaim": "immich_role",
    "scope": "openid email profile",
    "signingAlgorithm": "RS256",
    "storageLabelClaim": "preferred_username",
    "storageQuotaClaim": "immich_quota",
    "timeout": 30000,
    "tokenEndpointAuthMethod": "client_secret_post"
  },
  "passkey": {
    "enabled": true,
    "domain": null,
    "additionalDomains": []
  },
  "passwordLogin": {
    "enabled": true
  },
  "reverseGeocoding": {
    "enabled": true
  },
  "server": {
    "externalDomain": "",
    "loginPageMessage": "",
    "publicUsers": true,
    "mergePeopleAcrossOwners": false
  },
  "storageTemplate": {
    "enabled": false,
    "hashVerificationEnabled": true,
    "template": "{{y}}/{{y}}-{{MM}}-{{dd}}/{{filename}}"
  },
  "storageUsage": {
    "includeDerivatives": false
  },
  "templates": {
    "email": {
      "albumInviteTemplate": "",
      "albumUpdateTemplate": "",
      "welcomeTemplate": ""
    }
  },
  "theme": {
    "customCss": ""
  },
  "trash": {
    "days": 30,
    "enabled": true
  },
  "user": {
    "deleteDelay": 7
  }
}
```

</details>

:::tip
In Administration > Settings is a button to copy the current configuration to your clipboard.
So you can just grab it from there, paste it into a file and you're pretty much good to go.
:::

:::info Classification
The `classification` section configures [Auto-Classification](/features/auto-classification), which tags and archives photos automatically based on what is in them. Categories are empty by default. Here is an example with two of them:

```json
"classification": {
  "enabled": true,
  "categories": [
    {
      "name": "Nature",
      "prompts": ["a landscape photo of mountains", "a photo of a forest", "a sunset over water"],
      "similarity": 0.28,
      "action": "tag",
      "faceExclusion": "off",
      "enabled": true
    },
    {
      "name": "Screenshots",
      "prompts": ["a screenshot of a phone screen", "a screenshot of a website"],
      "similarity": 0.25,
      "action": "tag_and_archive",
      "faceExclusion": "off",
      "enabled": true
    }
  ]
}
```

The first category tags matching photos as `Auto/Nature`. The second tags and archives screenshots so they don't clutter your timeline.

`faceExclusion` controls whether the category skips assets with known human faces. Valid values are:

- `off`
- `any_assigned_face`
- `named_people`
- `named_visible_people`

Unassigned detected faces and pets are not counted as known human faces.

Face-aware categories require facial recognition. When facial recognition is disabled, categories with a non-`off` `faceExclusion` value are skipped.

See the [Auto-Classification docs](/features/auto-classification) for the full field reference and prompt writing tips.
:::

:::danger Pet recognition model changes bypass the confirmation dialog
`machineLearning.petRecognition.modelName` is destructive to change: every model has its own embedding space, so switching it **deletes all pet people and their embeddings and reprocesses the library**. The admin UI asks you to confirm first. Editing this file does not, so the purge just happens on the next start.

If pet detection is disabled at that moment, nothing is rebuilt: the reprocess is deferred until detection is enabled again. See [Pet Recognition](/features/pet-recognition).
:::

:::note Spatial Scene
`machineLearning.spatialScene.offer` is `suitable` (offer the **Spatial** button only on photos with a clear subject) or `all`. The threshold fields decide what counts as suitable and are applied each time a photo is opened, so changing them needs no reprocessing. Changing `modelName` recomputes every depth map. See [Spatial Scene](/features/spatial-scene).
:::

:::note Legacy `petDetection.modelName` values
Pet detection moved from YOLO to RF-DETR, and only cats and dogs are recorded. A legacy `yolo*` value in `machineLearning.petDetection.modelName` is silently rewritten to `rfdetr-nano` on read, so the value the server uses will not match what you wrote here. Set `rfdetr-nano` explicitly to keep the file honest. See [Pet Detection](/features/pet-detection).
:::

:::info Memories
The `memories` section configures generated memory retention and which memory types are globally available. The same values are available in **Administration → Settings → Memories** when no config file is in use.

```json
"memories": {
  "retentionDays": 365,
  "types": {}
}
```

- `retentionDays` is the number of days to keep unsaved generated memory records. Set it to `0` to keep memory records forever. Saved memories are not removed by retention cleanup.
- `types` is a per-type global availability map. Each key is a memory-type key; the value enables (`true`) or disables (`false`) that type for everyone. Omitted keys default to on. Valid keys are:
  - `on_this_day`: "N years ago" memories
  - `recent_trip`: recent trip memories
  - `month_recap`: a past year's photos from this calendar month
  - `favorites_throwback`: your favorite photos from this calendar month in a past year
  - `on_this_day_place`: a past year's on-this-day photos concentrated in one place
  - `season_recap`: a recap of a past meteorological season
  - `people_together`: two people or pets often photographed together in a past year
  - `video_moments`: videos filmed in this calendar month in a past year
  - `trip_anniversary`: a past trip resurfaced on the anniversary of the day it began
  - `themed`: photo themes like sunsets, food, and beach days, found automatically via smart search
  - `person_throwback`: a warm chapter with someone who has not appeared in your photos for a while
  - `person_over_years`: one person or pet, with photos from every year they are in
  - `place_over_years`: a place you keep going back to, with photos from every visit
  - `back_in_the_day`: the fullest week of a month at least five years ago
  - `random_day`: a well-photographed day from more than a year ago, picked at random
  - `random_place`: somewhere you have not been for a year or more, picked at random

For example, to disable recent trips globally and leave the rest on:

```json
"memories": {
  "types": {
    "recent_trip": false
  }
}
```

`themeMaxDistance` is the maximum CLIP cosine distance for the `themed` memory type (sunsets, food, beach days and the like, found by smart search instead of by tags). It only takes effect for values `0 < x < 2`; the default is `0.75`. Setting it to `0` disables the quality gate entirely, so every smart-search result within a themed year is accepted regardless of similarity.

This is a **text-to-image** distance, so it sits far higher than the image-to-image thresholds used for duplicate detection (`0.01`) or facial recognition (`0.5`). CLIP's modality gap means even a perfect textual match rarely scores below `~0.6`. Values under `0.5` will typically produce **no themed memories at all**. If themed memories stop appearing, raise this in small steps rather than lowering it. `themed` requires smart search to be enabled; see the [Memories docs](/features/memories).

`personThrowbackDormancyMonths` is how many months a person must be absent from your photos before the `person_throwback` memory type can resurface them. The default is `6`, and valid values run from `1` to `120`. Lower values surface more people, including some you still see regularly. Higher values concentrate the memory on people who have genuinely dropped out of your library. The gap itself is never shown in the memory and never affects ranking.

The config file only controls **global availability**. Within each available type, every user can still enable or disable it for themselves in their account settings. Disabling a type globally removes it from every user's settings and immediately hides existing unsaved memories of that type (saved memories are kept).

The per-type switches do not control whether the nightly task runs. To disable all generated memories, set `nightlyTasks.generateMemories` to `false`.

The older `memories.recentTrips` boolean is deprecated but still honored as an alias for `types["recent_trip"]`; an explicit `types` entry takes precedence over it. The older `memories.birthday` boolean is accepted and ignored: birthday memories are Immich's and have no switch.

See the [Memories docs](/features/memories) for details about how retention and generated-memory types work.
:::

:::info Storage Usage
`storageUsage.includeDerivatives` controls whether server-generated files (thumbnails and transcoded videos) count toward a user's storage usage. It defaults to `false`, matching upstream Immich, where only original files are counted. Turning it on changes both the figure shown to users and what their storage quota is enforced against, so the two can never disagree; it also reduces how much original media a user can upload within the same quota.

Storage usage is cached per user rather than computed on every request, so the figure has to be recalculated after you change this setting. On a config file install there is no "save settings" moment to trigger that, so the server recalculates it at startup whenever the flag is on. Edit the config file, restart the server, and the figure will be right once the recalculation finishes. From then on it is kept up to date by the nightly `nightlyTasks.syncQuotaUsage` task. If you set `syncQuotaUsage` to `false`, the figure is only refreshed on the next restart.
:::

### Step 2 - Specify the file location

:::note
If you have any `microservices` workers, they will also need to have the config file mounted to their container.
:::

In your `.env` file, set the variable `IMMICH_CONFIG_FILE` to the path of your config.
For more information, refer to the [Environment Variables](/install/environment-variables.md) section.

:::info Docker Compose
In your `.env` file, the variables `UPLOAD_LOCATION` and `DB_DATA_LOCATION` concern the location on the host.
However, the variable `IMMICH_CONFIG_FILE` concerns the location inside the container, and informs the `immich-server` container that a configuration file is present.

It is recommended to reuse this variable in your `docker-compose.yml`:

```yaml
volumes:
  - ./immich-config.json:${IMMICH_CONFIG_FILE}
```

:::
