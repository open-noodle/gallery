package de.opennoodle.gallery.ui.design.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color

/**
 * The primary colors of the Flutter app, by the names it stores. The values were exported from `color_scheme.dart` there
 * (Flutter 3.47.2, `ColorScheme.fromSeed`), so both apps show the same scheme without a color library here.
 */
enum class ColorPreset(private val lightHex: String, private val darkHex: String) {
  Indigo(
    "4150af ffffff dfe0ff 3a4379 bbc3ff 5b5d72 ffffff e0e1f9 434559 77536d ffffff ffd7f0 5d3c54 fbf8ff " +
      "221f20 46464f 525a92 303036 f2eff7 ba1a1a ffffff ffdad6 93000a 767680 c7c5d0 000000 fbf8ff dbd9e0 " +
      "efedf4 e9e7ef e4e1e9 f5f2fa ffffff dfe0ff bbc3ff 0c154b 3a4379 e0e1f9 c4c5dd 181a2c 434559 ffd7f0 " +
      "e6bad7 2d1227 5d3c54",
    "accbfa 00315d 204876 d4e3ff 3b608f bcc7db 263141 3d4758 d8e3f8 d9bde3 3d2946 543f5e f6d9ff 111318 " +
      "e1e2e9 c3c6cf a4c9fe e1e2e9 2e3035 ffb4ab 690005 93000a ffdad6 8d9199 43474e 000000 37393e 111318 " +
      "1d2024 272a2f 32353a 191c20 0c0e13 d4e3ff a4c9fe 001c39 204876 d8e3f8 bcc7db 111c2b 3d4758 f6d9ff " +
      "d9bde3 261430 543f5e",
  ),
  DeepPurple(
    "68548e ffffff ebddff 4f3d74 d2bcfd 635b70 ffffff e9def8 4b4358 7e525e ffffff ffd9e1 643b46 fef7ff " +
      "1d1b20 49454e 68548e 322f35 f5eff7 ba1a1a ffffff ffdad6 93000a 7a757f cbc4cf 000000 fef7ff ded8e0 " +
      "f2ecf4 ede6ee e7e0e8 f8f1fa ffffff ebddff d2bcfd 230f46 4f3d74 e9def8 cdc2db 1f182b 4b4358 ffd9e1 " +
      "f0b7c5 31101b 643b46",
    "d3bcfd 38265c 503d74 ebddff 68548e cdc2db 342d40 4b4358 e9def8 f0b7c5 4a2530 643b46 ffd9e1 151218 " +
      "e7e0e8 cbc4cf d3bcfd e7e0e8 322f35 ffb4ab 690005 93000a ffdad6 948f99 49454e 000000 3b383e 151218 " +
      "211f24 2c292f 36343a 1d1b20 0f0d13 ebddff d3bcfd 230f46 503d74 e9def8 cdc2db 1f182b 4b4358 ffd9e1 " +
      "f0b7c5 31101b 643b46",
  ),
  Pink(
    "884a69 ffffff ffd8e7 6d3351 fdb0d3 725762 ffffff fdd9e7 59404b 7f5539 ffffff ffdbc7 643e24 fff8f8 " +
      "21191d 504348 884a69 372e31 fcedf1 ba1a1a ffffff ffdad6 93000a 827378 d4c2c8 000000 fff8f8 e5d6da " +
      "f9eaee f4e4e9 eedfe3 fff0f4 ffffff ffd8e7 fdb0d3 380724 6d3351 fdd9e7 e0bdcb 2a151f 59404b ffdbc7 " +
      "f2bb99 301401 643e24",
    "fdb0d3 521d3a 6d3351 ffd8e7 884a69 e0bdcb 412a34 59404b fdd9e7 f2bb99 4a2810 643e24 ffdbc7 191114 " +
      "eedfe3 d4c2c8 fdb0d3 eedfe3 372e31 ffb4ab 690005 93000a ffdad6 9d8d92 504348 000000 40373a 191114 " +
      "251d21 30282b 3b3236 21191d 130c0f ffd8e7 fdb0d3 380724 6d3351 fdd9e7 e0bdcb 2a151f 59404b ffdbc7 " +
      "f2bb99 301401 643e24",
  ),
  Red(
    "904a41 ffffff ffdad5 73342c ffb4a9 775652 ffffff ffdad5 5d3f3b 705c2e ffffff fcdfa6 574419 fff8f7 " +
      "231918 534341 904a41 392e2c ffedea ba1a1a ffffff ffdad6 93000a 857370 d8c2be 000000 fff8f7 e8d6d3 " +
      "fceae7 f7e4e1 f1dedc fff0ee ffffff ffdad5 ffb4a9 3b0906 73342c ffdad5 e7bdb7 2c1512 5d3f3b fcdfa6 " +
      "dfc38c 251a00 574419",
    "ffb3ac 561e1a 73332f ffdad6 904a44 e7bdb8 442927 5d3f3c ffdad6 e1c38c 3f2d04 584419 fedea6 1a1110 " +
      "f1dedc d8c2bf ffb3ac f1dedc 392e2d ffb4ab 690005 93000a ffdad6 a08c8a 534341 000000 423735 1a1110 " +
      "271d1c 322826 3d3231 231918 140c0b ffdad6 ffb3ac 3b0908 73332f ffdad6 e7bdb8 2c1513 5d3f3c fedea6 " +
      "e1c38c 261900 584419",
  ),
  Orange(
    "a83900 ffffff ff5b01 521700 ffb59a 9e421b ffffff ff8c5f 742500 0060a8 ffffff 0195ff 002c52 fff8f6 " +
      "271812 5b4137 a83900 3e2c26 ffede7 ba1a1a ffffff ffdad6 93000a 8f7065 e4beb1 000000 fff8f6 f1d4ca " +
      "ffe9e2 ffe2d9 fadcd2 fff1ec ffffff ffdbcf ffb59a 380d00 802a00 ffdbcf ffb59a 380d00 7e2b04 d3e4ff " +
      "a1c9ff 001c38 004880",
    "ffb781 4e2600 d97718 341700 924c00 f7ba8d 4c2706 693f1c e7ac80 96ccff 003353 2397e4 002037 1a120b " +
      "f1dfd4 dbc2b1 ffb781 f1dfd4 392e27 ffb4ab 690005 93000a ffdad6 a38c7d 554336 000000 42372f 1a120b " +
      "271e17 322821 3e332b 231a13 150c07 ffdcc4 ffb781 2f1400 6f3800 ffdcc4 f7ba8d 2f1400 663d1a cee5ff " +
      "96ccff 001d32 004a76",
  ),
  Yellow(
    "7c580d ffffff ffdeac 5f4100 f0bf6d 6e5c3f ffffff f8dfbb 55442a 4e6543 ffffff d0eabf 374c2d fff8f3 " +
      "201b13 4e4539 7c580d 362f27 fbefe2 ba1a1a ffffff ffdad6 93000a 807567 d2c5b4 000000 fff8f3 e3d8cc " +
      "f8ecdf f2e6d9 ece1d4 fef2e5 ffffff ffdeac f0bf6d 281900 5f4100 f8dfbb dbc3a1 261904 55442a d0eabf " +
      "b5cea5 0c2006 374c2d",
    "f0bf6d 422c00 5f4100 ffdeac 7c580d dbc3a1 3d2e16 55442a f8dfbb b5cea5 213618 374c2d d0eabf 17130b " +
      "ece1d4 d2c5b4 f0bf6d ece1d4 362f27 ffb4ab 690005 93000a ffdad6 9b8f80 4e4539 000000 3f382f 17130b " +
      "241f17 2f2921 3a342b 201b13 120d07 ffdeac f0bf6d 281900 5f4100 f8dfbb dbc3a1 261904 55442a d0eabf " +
      "b5cea5 0c2006 374c2d",
  ),
  Lime(
    "5c631d ffffff e1e994 444b04 c5cd7a 5e6044 ffffff e4e5c1 46492e 3c665a ffffff beecdc 234e43 fcfaec " +
      "1c1c14 47483b 5c631d 313128 f3f1e4 ba1a1a ffffff ffdad6 93000a 787869 c8c7b7 000000 fcfaec dcdace " +
      "f0eee1 ebe8dc e5e3d6 f6f4e7 ffffff e1e994 c5cd7a 1a1d00 444b04 e4e5c1 c7c9a6 1b1d07 46492e beecdc " +
      "a2d0c1 002019 234e43",
    "c5cd7a 2f3300 444b04 e1e994 5c631d c7c9a6 30321a 46492e e4e5c1 a2d0c1 07372d 234e43 beecdc 13140c " +
      "e5e3d6 c8c7b7 c5cd7a e5e3d6 313128 ffb4ab 690005 93000a ffdad6 929282 47483b 000000 3a3a31 13140c " +
      "202018 2a2a22 35352d 1c1c14 0e0f08 e1e994 c5cd7a 1a1d00 444b04 e4e5c1 c7c9a6 1b1d07 46492e beecdc " +
      "a2d0c1 002019 234e43",
  ),
  Green(
    "39693b ffffff baf0b6 215026 9fd49c 526350 ffffff d5e8cf 3b4b39 39656b ffffff bcebf1 1f4d53 f7fbf2 " +
      "181d17 424940 39693b 2d322c eef2e9 ba1a1a ffffff ffdad6 93000a 72796f c2c9bd 000000 f7fbf2 d7dbd3 " +
      "ebefe6 e6e9e1 e0e4db f1f5ec ffffff baf0b6 9fd49c 002106 215026 d5e8cf b9ccb4 101f10 3b4b39 bcebf1 " +
      "a1ced5 001f23 1f4d53",
    "9fd49c 063911 215026 baf0b6 39693b b9ccb4 253424 3b4b39 d5e8cf a1ced5 00363c 1f4d53 bcebf1 10140f " +
      "e0e4db c2c9bd 9fd49c e0e4db 2d322c ffb4ab 690005 93000a ffdad6 8c9388 424940 000000 363a34 10140f " +
      "1c211b 272b25 323630 181d17 0b0f0a baf0b6 9fd49c 002106 215026 d5e8cf b9ccb4 101f10 3b4b39 bcebf1 " +
      "a1ced5 001f23 1f4d53",
  ),
  Cyan(
    "006876 ffffff a1efff 004e59 83d3e3 4a6268 ffffff cde7ed 334a50 545d7e ffffff dbe1ff 3c4665 f5fafc " +
      "171d1e 3f484a 006876 2b3133 ecf2f3 ba1a1a ffffff ffdad6 93000a 6f797b bfc8ca 000000 f5fafc d5dbdc " +
      "e9eff0 e3e9eb dee3e5 eff5f6 ffffff a1efff 83d3e3 001f25 004e59 cde7ed b1cbd1 051f23 334a50 dbe1ff " +
      "bcc5eb 101a37 3c4665",
    "83d3e3 00363e 004e59 a1efff 006876 b1cbd1 1c3439 334a50 cde7ed bcc5eb 262f4d 3c4665 dbe1ff 0e1416 " +
      "dee3e5 bfc8ca 83d3e3 dee3e5 2b3133 ffb4ab 690005 93000a ffdad6 899295 3f484a 000000 343a3c 0e1416 " +
      "1b2122 252b2c 303637 171d1e 090f10 a1efff 83d3e3 001f25 004e59 cde7ed b1cbd1 051f23 334a50 dbe1ff " +
      "bcc5eb 101a37 3c4665",
  ),
  SlateGray(
    "516164 ffffff d4e6e9 39494c b8cacd 576062 ffffff dbe4e6 3f484a 4a6267 ffffff cde7ec 334b4f faf9f9 " +
      "1b1c1c 464747 516164 2f3031 f2f0f0 ba1a1a ffffff ffdad6 93000a 777777 c7c6c6 000000 faf9f9 dbdad9 " +
      "efeded e9e8e8 e3e2e2 f4f3f3 ffffff d4e6e9 b8cacd 0e1e21 39494c dbe4e6 bfc8ca 141d1f 3f484a cde7ec " +
      "b1cbd0 051f23 334b4f",
    "b8cacd 233336 39494c d4e6e9 516164 bfc8ca 293234 3f484a dbe4e6 b1cbd0 1c3438 334b4f cde7ec 121414 " +
      "e3e2e2 c7c6c6 b8cacd e3e2e2 2f3031 ffb4ab 690005 93000a ffdad6 919191 464747 000000 383939 121414 " +
      "1f2020 292a2a 343535 1b1c1c 0d0e0f d4e6e9 b8cacd 0e1e21 39494c dbe4e6 bfc8ca 141d1f 3f484a cde7ec " +
      "b1cbd0 051f23 334b4f",
  ),
  ;

  fun scheme(dark: Boolean): ColorScheme {
    val c = (if (dark) darkHex else lightHex).split(' ').map { Color(0xFF000000 or it.toLong(16)) }
    return ColorScheme(
      primary = c[0],
      onPrimary = c[1],
      primaryContainer = c[2],
      onPrimaryContainer = c[3],
      inversePrimary = c[4],
      secondary = c[5],
      onSecondary = c[6],
      secondaryContainer = c[7],
      onSecondaryContainer = c[8],
      tertiary = c[9],
      onTertiary = c[10],
      tertiaryContainer = c[11],
      onTertiaryContainer = c[12],
      surface = c[13],
      onSurface = c[14],
      onSurfaceVariant = c[15],
      surfaceTint = c[16],
      inverseSurface = c[17],
      inverseOnSurface = c[18],
      error = c[19],
      onError = c[20],
      errorContainer = c[21],
      onErrorContainer = c[22],
      outline = c[23],
      outlineVariant = c[24],
      scrim = c[25],
      surfaceBright = c[26],
      surfaceDim = c[27],
      surfaceContainer = c[28],
      surfaceContainerHigh = c[29],
      surfaceContainerHighest = c[30],
      surfaceContainerLow = c[31],
      surfaceContainerLowest = c[32],
      primaryFixed = c[33],
      primaryFixedDim = c[34],
      onPrimaryFixed = c[35],
      onPrimaryFixedVariant = c[36],
      secondaryFixed = c[37],
      secondaryFixedDim = c[38],
      onSecondaryFixed = c[39],
      onSecondaryFixedVariant = c[40],
      tertiaryFixed = c[41],
      tertiaryFixedDim = c[42],
      onTertiaryFixed = c[43],
      onTertiaryFixedVariant = c[44],
      // Material 3 dropped these three; Compose still reads them.
      background = c[13],
      onBackground = c[14],
      surfaceVariant = c[30],
    )
  }
}
