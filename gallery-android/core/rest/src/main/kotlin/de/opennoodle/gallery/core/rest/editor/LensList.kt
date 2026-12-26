package de.opennoodle.gallery.core.rest.editor

/**
 * The lenses and the pictures they are made of, written by `web/src/lib/gallery/edit/export-lenses.ts` from those of the web.
 * A picture is its width, its height and its shapes: `f` is filled and `s` a line, with its color, its width and its ends.
 */
enum class LensId(val wire: String) {
  Freckles("freckles"),
  Blinds("blinds"),
  SoftHeart("soft_heart"),
  Smileys("smileys"),
  HeartHalo("heart_halo"),
  Retro("retro"),
  Time("time"),
  Grin("grin"),
  Cat("cat"),
  Bunny("bunny"),
  FlowerCrown("flower_crown"),
  HeartEyes("heart_eyes"),
  Shades("shades"),
  Moustache("moustache"),
  Party("party"),
  Crown("crown"),
  Santa("santa"),
  Reindeer("reindeer"),
  Astronaut("astronaut"),
  BigEyes("big_eyes"),
  TinyFace("tiny_face"),
  BigMouth("big_mouth");

  val lens: Lens get() = LensList.lenses.getValue(this)

  companion object {
    fun of(wire: String?): LensId? = entries.firstOrNull { it.wire == wire }
  }
}

enum class LensArt {
  Daisy,
  Smiley,
  DrawnHeart,
  SparklingHeart,
  RedHeart,
  PurpleHeart,
  YellowHeart,
  GreenHeart,
  PinkHeart,
  OvalShades,
  Shades,
  PartyHat,
  Crown,
  Moustache,
  SantaHat,
  Antlers,
  RedNose,
  CatEars,
  Whiskers,
  BunnyEars,
  BunnyNose,
  Flowers,
  Blossom,
  HeartEyes,
  Helmet,
  Snowflake,
  Star,
}

internal object LensList {
  val lenses: Map<LensId, Lens> = mapOf(
    LensId.Freckles to Lens(spots = LensArt.Daisy, hasBlush = true, mood = LensMood(tint = "#ffeedd", haze = "#ffd9b8", hazeOpacity = 0.1)),
    LensId.Blinds to Lens(hasBlush = true, mood = LensMood(tint = "#c9b3b5", haze = "#ffb27d", hazeOpacity = 0.05, hasBlinds = true)),
    LensId.SoftHeart to Lens(mood = LensMood(tint = "#efe6e2", haze = "#d8cfcb", hazeOpacity = 0.2, grain = 0.13), below = LensArt.DrawnHeart),
    LensId.Smileys to Lens(spots = LensArt.Smiley, hasBlush = true, mood = LensMood(tint = "#ffefd9", haze = "#e6cfae", hazeOpacity = 0.17, grain = 0.13, hasScratches = true)),
    LensId.HeartHalo to Lens(parts = listOf(LensPart(LensArt.SparklingHeart, -0.8, -2.05, 0.72, -0.25), LensPart(LensArt.SparklingHeart, 0.0, -2.3, 0.42), LensPart(LensArt.SparklingHeart, 0.75, -2.05, 0.7, 0.2), LensPart(LensArt.SparklingHeart, -1.35, -1.35, 0.85, -0.35), LensPart(LensArt.SparklingHeart, -0.1, -1.45, 0.92, 0.08), LensPart(LensArt.SparklingHeart, 1.05, -1.25, 0.9, 0.3), LensPart(LensArt.SparklingHeart, 1.75, -1.5, 0.5, 0.35)), hasBlush = true, mood = LensMood(tint = "#fff0ee", haze = "#ffd7dd", hazeOpacity = 0.11, grain = 0.1)),
    LensId.Retro to Lens(parts = listOf(LensPart(LensArt.OvalShades, 0.0, 0.1, 2.75, 0.06), LensPart(LensArt.PurpleHeart, -1.25, -1.1, 0.75, -0.1), LensPart(LensArt.PurpleHeart, -0.7, -1.65, 0.5, 0.15), LensPart(LensArt.RedHeart, 0.02, -1.4, 0.72), LensPart(LensArt.YellowHeart, 0.45, -2.0, 0.46, 0.2), LensPart(LensArt.PinkHeart, -0.6, -1.05, 0.3), LensPart(LensArt.RedHeart, -0.38, -1.25, 0.26, -0.3), LensPart(LensArt.PinkHeart, 0.42, -1.05, 0.34, 0.2), LensPart(LensArt.GreenHeart, 1.05, -1.2, 0.42, 0.25), LensPart(LensArt.PinkHeart, 1.45, -1.1, 0.24, 0.4), LensPart(LensArt.YellowHeart, 0.82, -0.62, 0.48, 0.3), LensPart(LensArt.GreenHeart, 1.25, -0.68, 0.36, 0.1)), mood = LensMood(tint = "#fff4e2", haze = "#ffeccc", hazeOpacity = 0.09)),
    LensId.Time to Lens(mood = LensMood(tint = "#dccfc4", haze = "#c8b299", hazeOpacity = 0.08), hasText = true),
    LensId.Grin to Lens(mood = LensMood(haze = "#ffffff", hazeOpacity = 0.05), bends = listOf(LensPull(0.0, 0.75, 2.1, 0.72, 1.32), LensPull(0.0, 1.05, 0.95, 0.62, 0.62))),
    LensId.Cat to Lens(parts = listOf(LensPart(LensArt.CatEars, 0.0, -1.55, 3.3), LensPart(LensArt.Whiskers, 0.0, 0.75, 3.0))),
    LensId.Bunny to Lens(parts = listOf(LensPart(LensArt.BunnyEars, 0.0, -2.3, 2.6), LensPart(LensArt.BunnyNose, 0.0, 0.95, 1.5))),
    LensId.FlowerCrown to Lens(parts = listOf(LensPart(LensArt.Flowers, 0.0, -1.35, 3.6), LensPart(LensArt.Blossom, -2.1, -0.4, 0.5, 0.4), LensPart(LensArt.Blossom, 2.2, 0.1, 0.42, 1.1), LensPart(LensArt.Blossom, -1.8, 1.3, 0.38, 0.8), LensPart(LensArt.Blossom, 1.7, 1.7, 0.5, 0.2))),
    LensId.HeartEyes to Lens(parts = listOf(LensPart(LensArt.HeartEyes, 0.0, 0.0, 2.3), LensPart(LensArt.RedHeart, -1.5, -1.3, 0.5, -0.3), LensPart(LensArt.RedHeart, 1.4, -1.6, 0.62, 0.25), LensPart(LensArt.RedHeart, 0.3, -2.1, 0.4, -0.1))),
    LensId.Shades to Lens(parts = listOf(LensPart(LensArt.Shades, 0.0, 0.05, 2.5))),
    LensId.Moustache to Lens(parts = listOf(LensPart(LensArt.Moustache, 0.0, 1.0, 1.9))),
    LensId.Party to Lens(parts = listOf(LensPart(LensArt.PartyHat, 0.0, -2.15, 1.7, 0.08))),
    LensId.Crown to Lens(parts = listOf(LensPart(LensArt.Crown, 0.0, -1.6, 2.0))),
    LensId.Santa to Lens(parts = listOf(LensPart(LensArt.SantaHat, 0.15, -1.75, 3.1), LensPart(LensArt.Snowflake, -2.2, -1.0, 0.5), LensPart(LensArt.Snowflake, 2.3, 0.5, 0.42, 0.3), LensPart(LensArt.Snowflake, -1.9, 1.4, 0.36, 0.5))),
    LensId.Reindeer to Lens(parts = listOf(LensPart(LensArt.Antlers, 0.0, -1.9, 3.8), LensPart(LensArt.RedNose, 0.0, 0.75, 0.75), LensPart(LensArt.Snowflake, -2.2, 0.0, 0.42), LensPart(LensArt.Snowflake, 2.2, 1.0, 0.5, 0.3))),
    LensId.Astronaut to Lens(parts = listOf(LensPart(LensArt.Helmet, 0.0, 0.3, 5.0), LensPart(LensArt.Star, -2.7, -2.0, 0.5, 0.2), LensPart(LensArt.Star, 2.8, -1.5, 0.4, -0.2))),
    LensId.BigEyes to Lens(bends = listOf(LensPull(-0.5, 0.0, 0.62, 0.42, 0.42), LensPull(0.5, 0.0, 0.62, 0.42, 0.42))),
    LensId.TinyFace to Lens(bends = listOf(LensPull(0.0, 0.4, 2.1, 2.1, 2.1))),
    LensId.BigMouth to Lens(bends = listOf(LensPull(0.0, 1.05, 1.15, 0.42, 0.42))),
  )

  /** Where they are on a face, and how large. */
  val spots: List<LensSpot> = listOf(
    LensSpot(0.0, -1.4, 1.0),
    LensSpot(-0.62, -1.12, 0.95),
    LensSpot(0.52, -1.05, 1.0),
    LensSpot(-0.1, -0.68, 1.1),
    LensSpot(0.98, -0.62, 0.9),
    LensSpot(-1.02, -0.72, 0.8),
    LensSpot(-0.04, 0.36, 1.05),
    LensSpot(-0.72, 0.5, 1.0),
    LensSpot(0.66, 0.62, 1.1),
    LensSpot(1.06, 0.2, 0.9),
    LensSpot(-1.1, 0.05, 0.85),
    LensSpot(-0.98, 0.95, 0.8),
    LensSpot(0.98, 0.95, 0.85),
    LensSpot(-0.6, 1.38, 0.9),
    LensSpot(0.52, 1.45, 0.9),
    LensSpot(0.0, 1.85, 1.05),
  )

  val art: Map<LensArt, String> = mapOf(
    LensArt.Daisy to "60 60|f ffc62eff M 39 14 C 39 21.18 34.97 27 30 27 C 25.03 27 21 21.18 21 14 C 21 6.82 25.03 1 30 1 C 34.97 1 39 6.82 39 14 Z|f ffc62eff M 48 33.62 C 41.17 35.83 34.39 33.8 32.85 29.07 C 31.32 24.35 35.61 18.71 42.44 16.5 C 49.26 14.28 56.04 16.31 57.58 21.04 C 59.12 25.77 54.83 31.4 48 33.62 Z|f ffc62eff M 32.12 48.23 C 27.9 42.43 27.74 35.35 31.76 32.43 C 35.78 29.51 42.47 31.85 46.69 37.65 C 50.91 43.46 51.07 50.54 47.05 53.46 C 43.02 56.38 36.34 54.04 32.12 48.23 Z|f ffc62eff M 13.31 37.65 C 17.53 31.85 24.22 29.51 28.24 32.43 C 32.26 35.35 32.1 42.43 27.88 48.23 C 23.66 54.04 16.98 56.38 12.95 53.46 C 8.93 50.54 9.09 43.46 13.31 37.65 Z|f ffc62eff M 17.56 16.5 C 24.39 18.71 28.68 24.35 27.15 29.07 C 25.61 33.8 18.83 35.83 12 33.62 C 5.17 31.4 0.88 25.77 2.42 21.04 C 3.96 16.31 10.74 14.28 17.56 16.5 Z|f c8571bff M 36 30 C 36 33.31 33.31 36 30 36 C 26.69 36 24 33.31 24 30 C 24 26.69 26.69 24 30 24 C 33.31 24 36 26.69 36 30 Z",
    LensArt.Smiley to "60 60|f fff3d6d9 M 57 30 C 57 44.91 44.91 57 30 57 C 15.09 57 3 44.91 3 30 C 3 15.09 15.09 3 30 3 C 44.91 3 57 15.09 57 30 Z|s 17140fff 4 butt miter M 55 30 C 55 43.81 43.81 55 30 55 C 16.19 55 5 43.81 5 30 C 5 16.19 16.19 5 30 5 C 43.81 5 55 16.19 55 30 Z|f 17140fff M 25 23 C 25 25.76 23.66 28 22 28 C 20.34 28 19 25.76 19 23 C 19 20.24 20.34 18 22 18 C 23.66 18 25 20.24 25 23 Z|f 17140fff M 41 23 C 41 25.76 39.66 28 38 28 C 36.34 28 35 25.76 35 23 C 35 20.24 36.34 18 38 18 C 39.66 18 41 20.24 41 23 Z|s 17140fff 4 round miter M 16 35 C 25.33 45 34.67 45 44 35",
    LensArt.DrawnHeart to "100 100|s ffffffff 5 round round M 50 94 C 28 74 6 52 8 28 C 10 8 34 2 44 22 C 46.67 27.33 48 33.33 48 40 C 50.67 24 57.33 13.33 68 8 C 84 1 96 14 92 30 C 87 54 68 72 50 94 C 52.67 94.67 54.67 95.67 56 97",
    LensArt.SparklingHeart to "110 100|f ff4fb4ff M 50 88 C 6 56 -4 30 12 12 C 26 -2 44 4 50 20 C 56 4 74 -2 88 12 C 104 30 94 56 50 88 Z|f e02a96ff M 50 88 C 6 56 -4 30 12 12 C 8 36 26 60 50 88 Z|f ffd84dff M 90 0 L 95 13 L 108 18 L 95 23 L 90 36 L 85 23 L 72 18 L 85 13 Z|f ffd84dff M 16 56 L 20 66 L 30 70 L 20 74 L 16 84 L 12 74 L 2 70 L 12 66 Z",
    LensArt.RedHeart to "100 90|f f0343fff M 50 88 C 6 56 -4 30 12 12 C 26 -2 44 4 50 20 C 56 4 74 -2 88 12 C 104 30 94 56 50 88 Z|s ffffff99 6 round miter M 20 20 C 25.33 13.33 31.33 11.33 38 14",
    LensArt.PurpleHeart to "100 90|f a24bffff M 50 88 C 6 56 -4 30 12 12 C 26 -2 44 4 50 20 C 56 4 74 -2 88 12 C 104 30 94 56 50 88 Z|s ffffff99 6 round miter M 20 20 C 25.33 13.33 31.33 11.33 38 14",
    LensArt.YellowHeart to "100 90|f ffd02eff M 50 88 C 6 56 -4 30 12 12 C 26 -2 44 4 50 20 C 56 4 74 -2 88 12 C 104 30 94 56 50 88 Z|s ffffff99 6 round miter M 20 20 C 25.33 13.33 31.33 11.33 38 14",
    LensArt.GreenHeart to "100 90|f 35d14aff M 50 88 C 6 56 -4 30 12 12 C 26 -2 44 4 50 20 C 56 4 74 -2 88 12 C 104 30 94 56 50 88 Z|s ffffff99 6 round miter M 20 20 C 25.33 13.33 31.33 11.33 38 14",
    LensArt.PinkHeart to "100 90|f ff56b8ff M 50 88 C 6 56 -4 30 12 12 C 26 -2 44 4 50 20 C 56 4 74 -2 88 12 C 104 30 94 56 50 88 Z|s ffffff99 6 round miter M 20 20 C 25.33 13.33 31.33 11.33 38 14",
    LensArt.OvalShades to "120 52|f ecebe6ff M 50 20 C 56.67 15.33 63.33 15.33 70 20 L 70 30 C 63.33 26 56.67 26 50 30 Z|f f4f3eeff M 57 26 C 57 39.25 44.46 50 29 50 C 13.54 50 1 39.25 1 26 C 1 12.75 13.54 2 29 2 C 44.46 2 57 12.75 57 26 Z|s c9c7bdff 1.5 butt miter M 57 26 C 57 39.25 44.46 50 29 50 C 13.54 50 1 39.25 1 26 C 1 12.75 13.54 2 29 2 C 44.46 2 57 12.75 57 26 Z|f f4f3eeff M 119 26 C 119 39.25 106.46 50 91 50 C 75.54 50 63 39.25 63 26 C 63 12.75 75.54 2 91 2 C 106.46 2 119 12.75 119 26 Z|s c9c7bdff 1.5 butt miter M 119 26 C 119 39.25 106.46 50 91 50 C 75.54 50 63 39.25 63 26 C 63 12.75 75.54 2 91 2 C 106.46 2 119 12.75 119 26 Z|f 101113ff M 49 26 C 49 34.84 40.05 42 29 42 C 17.95 42 9 34.84 9 26 C 9 17.16 17.95 10 29 10 C 40.05 10 49 17.16 49 26 Z|f 101113ff M 111 26 C 111 34.84 102.05 42 91 42 C 79.95 42 71 34.84 71 26 C 71 17.16 79.95 10 91 10 C 102.05 10 111 17.16 111 26 Z|s ffffff55 3 round miter M 16 20 C 21.33 14.67 27.33 13 34 15 M 78 20 C 83.33 14.67 89.33 13 96 15",
    LensArt.Shades to "100 36|f ff4d6dff M 4 6 L 96 6 L 93 14 L 7 14 Z|f 16171bff M 6 8 L 44 8 L 41 26 C 39 31.33 34.33 34 27 34 C 19.67 34 14 31.33 10 26 Z|s ff4d6dff 3 butt miter M 6 8 L 44 8 L 41 26 C 39 31.33 34.33 34 27 34 C 19.67 34 14 31.33 10 26 Z|f 16171bff M 56 8 L 94 8 L 90 26 C 88 31.33 83.33 34 76 34 C 68.67 34 63 31.33 59 26 Z|s ff4d6dff 3 butt miter M 56 8 L 94 8 L 90 26 C 88 31.33 83.33 34 76 34 C 68.67 34 63 31.33 59 26 Z|f ffffff44 M 12 12 L 24 12 L 16 26 Z|f ffffff44 M 62 12 L 74 12 L 66 26 Z",
    LensArt.PartyHat to "100 124|f e8476aff M 50 12 L 92 112 C 64 121.33 36 121.33 8 112 Z|f c22f52ff M 50 12 L 92 112 C 81.33 116 71.33 118.33 62 119 Z|f ffd84dff M 36 46 L 60 36 L 65 49 L 29 63 Z M 22 78 L 74 58 L 80 72 L 16 96 Z|f ffffffff M 61 12 C 61 18.08 56.08 23 50 23 C 43.92 23 39 18.08 39 12 C 39 5.92 43.92 1 50 1 C 56.08 1 61 5.92 61 12 Z",
    LensArt.Crown to "100 66|f f6c02dff M 6 60 L 2 14 L 28 34 L 50 4 L 72 34 L 98 14 L 94 60 Z|f c98f10ff M 6 60 L 5 50 L 95 50 L 94 60 Z|f e2344fff M 56 44 C 56 47.31 53.31 50 50 50 C 46.69 50 44 47.31 44 44 C 44 40.69 46.69 38 50 38 C 53.31 38 56 40.69 56 44 Z|f 3f7de0ff M 28 46 C 28 48.21 26.21 50 24 50 C 21.79 50 20 48.21 20 46 C 20 43.79 21.79 42 24 42 C 26.21 42 28 43.79 28 46 Z|f 3f7de0ff M 80 46 C 80 48.21 78.21 50 76 50 C 73.79 50 72 48.21 72 46 C 72 43.79 73.79 42 76 42 C 78.21 42 80 43.79 80 46 Z",
    LensArt.Moustache to "100 34|f 2a1b14ff M 50 9 C 42 -2 24 0 18 12 C 13 21 6 21 1 16 C 3 30 17 35 29 32 C 39 30 46 24 50 18 C 54 24 61 30 71 32 C 83 35 97 30 99 16 C 94 21 87 21 82 12 C 76 0 58 -2 50 9 Z",
    LensArt.SantaHat to "130 104|f d6293eff M 18 82 C 23.33 31.33 45.33 8 84 12 C 104 16 115.33 30.67 118 56 C 108.67 48 101.33 45.33 96 48 C 104 60 108 72 108 84 Z|f a81d30ff M 96 48 C 86.67 38.67 76 34 64 34 C 78.67 39.33 93.33 56 108 84 L 108 84 C 108 72 104 60 96 48 Z|f ffffffff M 130 60 C 130 66.63 124.63 72 118 72 C 111.37 72 106 66.63 106 60 C 106 53.37 111.37 48 118 48 C 124.63 48 130 53.37 130 60 Z|f ffffffff M 20 76 L 104 76 C 110.63 76 116 81.37 116 88 L 116 88 C 116 94.63 110.63 100 104 100 L 20 100 C 13.37 100 8 94.63 8 88 L 8 88 C 8 81.37 13.37 76 20 76 Z",
    LensArt.Antlers to "160 90|s 8a5a33ff 9 round miter M 58 88 C 52.67 62.67 40.67 48 22 44 M 40 52 C 34.67 37.33 34 23.33 38 10 M 26 45 C 16.67 41.67 10.67 34 8 22 M 102 88 C 107.33 62.67 119.33 48 138 44 M 120 52 C 125.33 37.33 126 23.33 122 10 M 134 45 C 143.33 41.67 149.33 34 152 22",
    LensArt.RedNose to "40 40|f e3263aff M 38 20 C 38 29.94 29.94 38 20 38 C 10.06 38 2 29.94 2 20 C 2 10.06 10.06 2 20 2 C 29.94 2 38 10.06 38 20 Z|f ffffff99 M 19 13 C 19 15.76 16.76 18 14 18 C 11.24 18 9 15.76 9 13 C 9 10.24 11.24 8 14 8 C 16.76 8 19 10.24 19 13 Z",
    LensArt.CatEars to "150 80|f 2b2b33ff M 8 78 C 6.67 43.33 10.67 18.67 20 4 C 37.33 13.33 52 28 64 48 Z M 142 78 C 143.33 43.33 139.33 18.67 130 4 C 112.67 13.33 98 28 86 48 Z|f f29ab0ff M 20 66 C 18.67 48.67 20.67 34 26 22 C 35.33 28.67 43.33 38 50 50 Z M 130 66 C 131.33 48.67 129.33 34 124 22 C 114.67 28.67 106.67 38 100 50 Z",
    LensArt.Whiskers to "150 56|f f29ab0ff M 66 14 C 72 8.67 78 8.67 84 14 C 82.67 20.67 79.67 24.67 75 26 C 70.33 24.67 67.33 20.67 66 14 Z|s 2b2b33ff 3 round miter M 75 26 L 75 33 C 70.33 39 65.33 40.33 60 37 M 75 33 C 79.67 39 84.67 40.33 90 37|s ffffffff 3.5 round miter M 42 22 L 4 14 M 42 30 L 2 32 M 44 38 L 8 50 M 108 22 L 146 14 M 108 30 L 148 32 M 106 38 L 142 50",
    LensArt.BunnyEars to "130 130|f f4f0eeff M 50 128 C 22 82.67 14 43.33 26 10 C 31.33 0.67 37.33 0.67 44 10 C 58.67 40.67 66 78 66 122 Z M 80 128 C 108 82.67 116 43.33 104 10 C 98.67 0.67 92.67 0.67 86 10 C 71.33 40.67 64 78 64 122 Z|f f7b9c8ff M 50 108 C 32.67 76 26.67 48 32 24 C 34.67 18.67 37.33 18.67 40 24 C 49.33 49.33 54.67 77.33 56 108 Z M 80 108 C 97.33 76 103.33 48 98 24 C 95.33 18.67 92.67 18.67 90 24 C 80.67 49.33 75.33 77.33 74 108 Z",
    LensArt.BunnyNose to "80 62|f ffffffff M 46 26 C 46 33.73 37.05 40 26 40 C 14.95 40 6 33.73 6 26 C 6 18.27 14.95 12 26 12 C 37.05 12 46 18.27 46 26 Z|f ffffffff M 74 26 C 74 33.73 65.05 40 54 40 C 42.95 40 34 33.73 34 26 C 34 18.27 42.95 12 54 12 C 65.05 12 74 18.27 74 26 Z|f f29ab0ff M 32 12 C 37.33 8 42.67 8 48 12 C 46.67 18 44 21.67 40 23 C 36 21.67 33.33 18 32 12 Z|f ffffffff M 34 36 L 37 36 C 38.66 36 40 37.34 40 39 L 40 53 C 40 54.66 38.66 56 37 56 L 34 56 C 32.34 56 31 54.66 31 53 L 31 39 C 31 37.34 32.34 36 34 36 Z|s ccccccff 1 butt miter M 34 36 L 37 36 C 38.66 36 40 37.34 40 39 L 40 53 C 40 54.66 38.66 56 37 56 L 34 56 C 32.34 56 31 54.66 31 53 L 31 39 C 31 37.34 32.34 36 34 36 Z|f ffffffff M 43 36 L 46 36 C 47.66 36 49 37.34 49 39 L 49 53 C 49 54.66 47.66 56 46 56 L 43 56 C 41.34 56 40 54.66 40 53 L 40 39 C 40 37.34 41.34 36 43 36 Z|s ccccccff 1 butt miter M 43 36 L 46 36 C 47.66 36 49 37.34 49 39 L 49 53 C 49 54.66 47.66 56 46 56 L 43 56 C 41.34 56 40 54.66 40 53 L 40 39 C 40 37.34 41.34 36 43 36 Z",
    LensArt.Flowers to "170 70|s 3f7d4bff 7 butt miter M 10 56 C 60 21.33 110 21.33 160 56|f ff8fa3ff M 24.76 41.94 C 24.76 47.11 21.73 51.3 18 51.3 C 14.27 51.3 11.24 47.11 11.24 41.94 C 11.24 36.77 14.27 32.58 18 32.58 C 21.73 32.58 24.76 36.77 24.76 41.94 Z|f ff8fa3ff M 27.75 53.94 C 22.84 55.54 17.92 53.95 16.76 50.4 C 15.61 46.85 18.66 42.68 23.58 41.08 C 28.49 39.48 33.41 41.07 34.57 44.62 C 35.72 48.17 32.67 52.34 27.75 53.94 Z|f ff8fa3ff M 17.27 60.49 C 14.23 56.31 14.22 51.14 17.24 48.95 C 20.26 46.75 25.17 48.37 28.21 52.55 C 31.24 56.73 31.26 61.9 28.24 64.09 C 25.22 66.29 20.31 64.68 17.27 60.49 Z|f ff8fa3ff M 7.79 52.55 C 10.83 48.37 15.74 46.75 18.76 48.95 C 21.78 51.14 21.77 56.31 18.73 60.49 C 15.69 64.68 10.78 66.29 7.76 64.09 C 4.74 61.9 4.76 56.73 7.79 52.55 Z|f ff8fa3ff M 12.42 41.08 C 17.34 42.68 20.39 46.85 19.24 50.4 C 18.08 53.95 13.16 55.54 8.25 53.94 C 3.33 52.34 0.28 48.17 1.43 44.62 C 2.59 41.07 7.51 39.48 12.42 41.08 Z|f e09f1fff M 22.68 50 C 22.68 52.58 20.58 54.68 18 54.68 C 15.42 54.68 13.32 52.58 13.32 50 C 13.32 47.42 15.42 45.32 18 45.32 C 20.58 45.32 22.68 47.42 22.68 50 Z|f ffd166ff M 51.28 25.32 C 51.28 30.89 48.02 35.4 44 35.4 C 39.98 35.4 36.72 30.89 36.72 25.32 C 36.72 19.75 39.98 15.24 44 15.24 C 48.02 15.24 51.28 19.75 51.28 25.32 Z|f ffd166ff M 54.5 38.24 C 49.21 39.96 43.91 38.26 42.67 34.43 C 41.43 30.61 44.71 26.11 50.01 24.39 C 55.3 22.67 60.6 24.38 61.84 28.2 C 63.08 32.03 59.8 36.52 54.5 38.24 Z|f ffd166ff M 43.21 45.3 C 39.94 40.8 39.92 35.23 43.18 32.87 C 46.43 30.5 51.72 32.24 54.99 36.74 C 58.26 41.25 58.28 46.81 55.03 49.18 C 51.77 51.54 46.48 49.81 43.21 45.3 Z|f ffd166ff M 33.01 36.74 C 36.28 32.24 41.57 30.5 44.82 32.87 C 48.08 35.23 48.06 40.8 44.79 45.3 C 41.52 49.81 36.23 51.54 32.97 49.18 C 29.72 46.81 29.74 41.25 33.01 36.74 Z|f ffd166ff M 37.99 24.39 C 43.29 26.11 46.57 30.61 45.33 34.43 C 44.09 38.26 38.79 39.96 33.5 38.24 C 28.2 36.52 24.92 32.03 26.16 28.2 C 27.4 24.38 32.7 22.67 37.99 24.39 Z|f e09f1fff M 49.04 34 C 49.04 36.78 46.78 39.04 44 39.04 C 41.22 39.04 38.96 36.78 38.96 34 C 38.96 31.22 41.22 28.96 44 28.96 C 46.78 28.96 49.04 31.22 49.04 34 Z|f ff5d8fff M 80.84 13.46 C 80.84 20.22 76.88 25.7 72 25.7 C 67.12 25.7 63.16 20.22 63.16 13.46 C 63.16 6.7 67.12 1.22 72 1.22 C 76.88 1.22 80.84 6.7 80.84 13.46 Z|f ff5d8fff M 84.76 29.15 C 78.33 31.24 71.89 29.17 70.38 24.53 C 68.87 19.88 72.86 14.42 79.29 12.34 C 85.72 10.25 92.16 12.32 93.67 16.96 C 95.17 21.6 91.18 27.06 84.76 29.15 Z|f ff5d8fff M 71.04 37.72 C 67.07 32.25 67.05 25.49 71 22.62 C 74.95 19.75 81.37 21.86 85.35 27.33 C 89.32 32.8 89.34 39.56 85.39 42.43 C 81.44 45.3 75.02 43.19 71.04 37.72 Z|f ff5d8fff M 58.65 27.33 C 62.63 21.86 69.05 19.75 73 22.62 C 76.95 25.49 76.93 32.25 72.96 37.72 C 68.98 43.19 62.56 45.3 58.61 42.43 C 54.66 39.56 54.68 32.8 58.65 27.33 Z|f ff5d8fff M 64.71 12.34 C 71.14 14.42 75.13 19.88 73.62 24.53 C 72.11 29.17 65.67 31.24 59.24 29.15 C 52.82 27.06 48.83 21.6 50.33 16.96 C 51.84 12.32 58.28 10.25 64.71 12.34 Z|f e09f1fff M 78.12 24 C 78.12 27.38 75.38 30.12 72 30.12 C 68.62 30.12 65.88 27.38 65.88 24 C 65.88 20.62 68.62 17.88 72 17.88 C 75.38 17.88 78.12 20.62 78.12 24 Z|f fff3f3ff M 110.32 14.08 C 110.32 20.44 106.6 25.6 102 25.6 C 97.4 25.6 93.68 20.44 93.68 14.08 C 93.68 7.72 97.4 2.56 102 2.56 C 106.6 2.56 110.32 7.72 110.32 14.08 Z|f fff3f3ff M 114.01 28.85 C 107.95 30.81 101.9 28.86 100.48 24.49 C 99.06 20.12 102.81 14.99 108.86 13.02 C 114.91 11.06 120.97 13 122.39 17.37 C 123.81 21.74 120.06 26.88 114.01 28.85 Z|f fff3f3ff M 101.1 36.92 C 97.36 31.77 97.34 25.41 101.06 22.71 C 104.78 20 110.82 21.99 114.56 27.14 C 118.3 32.28 118.32 38.64 114.6 41.35 C 110.88 44.05 104.84 42.06 101.1 36.92 Z|f fff3f3ff M 89.44 27.14 C 93.18 21.99 99.22 20 102.94 22.71 C 106.66 25.41 106.64 31.77 102.9 36.92 C 99.16 42.06 93.12 44.05 89.4 41.35 C 85.68 38.64 85.7 32.28 89.44 27.14 Z|f fff3f3ff M 95.14 13.02 C 101.19 14.99 104.94 20.12 103.52 24.49 C 102.1 28.86 96.05 30.81 89.99 28.85 C 83.94 26.88 80.19 21.74 81.61 17.37 C 83.03 13 89.09 11.06 95.14 13.02 Z|f e09f1fff M 107.76 24 C 107.76 27.18 105.18 29.76 102 29.76 C 98.82 29.76 96.24 27.18 96.24 24 C 96.24 20.82 98.82 18.24 102 18.24 C 105.18 18.24 107.76 20.82 107.76 24 Z|f c77dffff M 137.28 26.32 C 137.28 31.89 134.02 36.4 130 36.4 C 125.98 36.4 122.72 31.89 122.72 26.32 C 122.72 20.75 125.98 16.24 130 16.24 C 134.02 16.24 137.28 20.75 137.28 26.32 Z|f c77dffff M 140.5 39.24 C 135.21 40.96 129.91 39.26 128.67 35.43 C 127.43 31.61 130.71 27.11 136.01 25.39 C 141.3 23.67 146.6 25.38 147.84 29.2 C 149.08 33.03 145.8 37.52 140.5 39.24 Z|f c77dffff M 129.21 46.3 C 125.94 41.8 125.92 36.23 129.18 33.87 C 132.43 31.5 137.72 33.24 140.99 37.74 C 144.26 42.25 144.28 47.81 141.03 50.18 C 137.77 52.54 132.48 50.81 129.21 46.3 Z|f c77dffff M 119.01 37.74 C 122.28 33.24 127.57 31.5 130.82 33.87 C 134.08 36.23 134.06 41.8 130.79 46.3 C 127.52 50.81 122.23 52.54 118.97 50.18 C 115.72 47.81 115.74 42.25 119.01 37.74 Z|f c77dffff M 123.99 25.39 C 129.29 27.11 132.57 31.61 131.33 35.43 C 130.09 39.26 124.79 40.96 119.5 39.24 C 114.2 37.52 110.92 33.03 112.16 29.2 C 113.4 25.38 118.7 23.67 123.99 25.39 Z|f e09f1fff M 135.04 35 C 135.04 37.78 132.78 40.04 130 40.04 C 127.22 40.04 124.96 37.78 124.96 35 C 124.96 32.22 127.22 29.96 130 29.96 C 132.78 29.96 135.04 32.22 135.04 35 Z|f ff8fa3ff M 159.24 42.56 C 159.24 47.33 156.45 51.2 153 51.2 C 149.55 51.2 146.76 47.33 146.76 42.56 C 146.76 37.79 149.55 33.92 153 33.92 C 156.45 33.92 159.24 37.79 159.24 42.56 Z|f ff8fa3ff M 162 53.64 C 157.47 55.11 152.92 53.65 151.86 50.37 C 150.79 47.09 153.61 43.24 158.15 41.77 C 162.69 40.29 167.23 41.75 168.29 45.03 C 169.36 48.31 166.54 52.16 162 53.64 Z|f ff8fa3ff M 152.32 59.69 C 149.52 55.83 149.51 51.05 152.29 49.03 C 155.08 47 159.62 48.49 162.42 52.35 C 165.23 56.21 165.24 60.98 162.45 63.01 C 159.66 65.03 155.13 63.55 152.32 59.69 Z|f ff8fa3ff M 143.58 52.35 C 146.38 48.49 150.92 47 153.71 49.03 C 156.49 51.05 156.48 55.83 153.68 59.69 C 150.87 63.55 146.34 65.03 143.55 63.01 C 140.76 60.98 140.77 56.21 143.58 52.35 Z|f ff8fa3ff M 147.85 41.77 C 152.39 43.24 155.21 47.09 154.14 50.37 C 153.08 53.65 148.53 55.11 144 53.64 C 139.46 52.16 136.64 48.31 137.71 45.03 C 138.77 41.75 143.31 40.29 147.85 41.77 Z|f e09f1fff M 157.32 50 C 157.32 52.39 155.39 54.32 153 54.32 C 150.61 54.32 148.68 52.39 148.68 50 C 148.68 47.61 150.61 45.68 153 45.68 C 155.39 45.68 157.32 47.61 157.32 50 Z",
    LensArt.Blossom to "80 80|f ffb3c7ff M 40 40 C 22 26 26 4 40 10 C 54 4 58 26 40 40 Z|f ffb3c7ff M 40 40 C 47.75 18.55 69.91 15.56 68.53 30.73 C 78.56 42.19 58.88 52.79 40 40 Z|f ffb3c7ff M 40 40 C 62.79 40.75 72.49 60.9 57.63 64.27 C 49.83 77.35 33.67 61.91 40 40 Z|f ffb3c7ff M 40 40 C 46.33 61.91 30.17 77.35 22.37 64.27 C 7.51 60.9 17.21 40.75 40 40 Z|f ffb3c7ff M 40 40 C 21.12 52.79 1.44 42.19 11.47 30.73 C 10.09 15.56 32.25 18.55 40 40 Z|f e8890cff M 47 40 C 47 43.87 43.87 47 40 47 C 36.13 47 33 43.87 33 40 C 33 36.13 36.13 33 40 33 C 43.87 33 47 36.13 47 40 Z",
    LensArt.HeartEyes to "120 52|f ef3f5bff M 28 50 C 4 32 -2 18 8 8 C 16 1 25 5 28 13 C 31 5 40 1 48 8 C 58 18 52 32 28 50 Z M 92 50 C 68 32 62 18 72 8 C 80 1 89 5 92 13 C 95 5 104 1 112 8 C 122 18 116 32 92 50 Z|s ffffffbb 4 round miter M 12 14 C 14.67 10 18 8.67 22 10 M 76 14 C 78.67 10 82 8.67 86 10",
    LensArt.Helmet to "200 200|f 9cc9ff22 M 188 96 C 188 144.6 148.6 184 100 184 C 51.4 184 12 144.6 12 96 C 12 47.4 51.4 8 100 8 C 148.6 8 188 47.4 188 96 Z|s eef1f6ff 13 butt miter M 188 96 C 188 144.6 148.6 184 100 184 C 51.4 184 12 144.6 12 96 C 12 47.4 51.4 8 100 8 C 148.6 8 188 47.4 188 96 Z|s ffffffcc 9 round miter M 34 74 C 43.33 47.33 60.67 31.33 86 26|f dfe3eaff M 34 166 L 166 166 L 178 198 L 22 198 Z|f e8572fff M 80 172 L 120 172 C 123.31 172 126 174.69 126 178 L 126 180 C 126 183.31 123.31 186 120 186 L 80 186 C 76.69 186 74 183.31 74 180 L 74 178 C 74 174.69 76.69 172 80 172 Z|f e8572fff M 9 84 L 11 84 C 14.87 84 18 87.13 18 91 L 18 113 C 18 116.87 14.87 120 11 120 L 9 120 C 5.13 120 2 116.87 2 113 L 2 91 C 2 87.13 5.13 84 9 84 Z|f e8572fff M 189 84 L 191 84 C 194.87 84 198 87.13 198 91 L 198 113 C 198 116.87 194.87 120 191 120 L 189 120 C 185.13 120 182 116.87 182 113 L 182 91 C 182 87.13 185.13 84 189 84 Z",
    LensArt.Snowflake to "80 80|s e8f4ffff 5 round miter M 40 6 L 40 74 M 30 14 L 40 23 L 50 14 M 30 66 L 40 57 L 50 66|s e8f4ffff 5 round miter M 69.44 23 L 10.56 57 M 57.52 18.34 L 54.72 31.5 L 67.52 35.66 M 12.48 44.34 L 25.28 48.5 L 22.48 61.66|s e8f4ffff 5 round miter M 69.44 57 L 10.56 23 M 67.52 44.34 L 54.72 48.5 L 57.52 61.66 M 22.48 18.34 L 25.28 31.5 L 12.48 35.66",
    LensArt.Star to "90 86|f ffd43bff M 45 4 L 57 31 L 86 34 L 64 54 L 71 83 L 45 68 L 19 83 L 26 54 L 4 34 L 33 31 Z|s f08c00ff 4 butt round M 45 4 L 57 31 L 86 34 L 64 54 L 71 83 L 45 68 L 19 83 L 26 54 L 4 34 L 33 31 Z",
  )
}
