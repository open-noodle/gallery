package de.opennoodle.gallery.core.model

import java.util.Locale
import java.util.concurrent.ConcurrentHashMap

/**
 * The countries of photos, as the reader calls them. The server stores a country by its English name and never its code, so the name
 * is looked up here and the system says it in the app's language. For showing, matching and sorting only: filters and requests keep
 * the stored name. The web does the same (`country-names.ts`), and `fixtures/country_names` holds what all three agree on.
 */
object CountryNames {
  /** What the server stores (the Country column of GeoNames' `countryInfo.txt`), with its ISO 3166-1 code. */
  val codes: Map<String, String> = mapOf(
    "Afghanistan" to "AF", "Aland Islands" to "AX", "Albania" to "AL", "Algeria" to "DZ", "American Samoa" to "AS", "Andorra" to "AD",
    "Angola" to "AO", "Anguilla" to "AI", "Antarctica" to "AQ", "Antigua and Barbuda" to "AG", "Argentina" to "AR", "Armenia" to "AM",
    "Aruba" to "AW", "Australia" to "AU", "Austria" to "AT", "Azerbaijan" to "AZ", "Bahamas" to "BS", "Bahrain" to "BH", "Bangladesh" to "BD",
    "Barbados" to "BB", "Belarus" to "BY", "Belgium" to "BE", "Belize" to "BZ", "Benin" to "BJ", "Bermuda" to "BM", "Bhutan" to "BT",
    "Bolivia" to "BO", "Bonaire, Saint Eustatius and Saba" to "BQ", "Bosnia and Herzegovina" to "BA", "Botswana" to "BW", "Bouvet Island" to "BV",
    "Brazil" to "BR", "British Indian Ocean Territory" to "IO", "British Virgin Islands" to "VG", "Brunei" to "BN", "Bulgaria" to "BG",
    "Burkina Faso" to "BF", "Burundi" to "BI", "Cabo Verde" to "CV", "Cambodia" to "KH", "Cameroon" to "CM", "Canada" to "CA",
    "Cayman Islands" to "KY", "Central African Republic" to "CF", "Chad" to "TD", "Chile" to "CL", "China" to "CN", "Christmas Island" to "CX",
    "Cocos Islands" to "CC", "Colombia" to "CO", "Comoros" to "KM", "Cook Islands" to "CK", "Costa Rica" to "CR", "Croatia" to "HR", "Cuba" to "CU",
    "Curacao" to "CW", "Cyprus" to "CY", "Czechia" to "CZ", "Democratic Republic of the Congo" to "CD", "Denmark" to "DK", "Djibouti" to "DJ",
    "Dominica" to "DM", "Dominican Republic" to "DO", "Ecuador" to "EC", "Egypt" to "EG", "El Salvador" to "SV", "Equatorial Guinea" to "GQ",
    "Eritrea" to "ER", "Estonia" to "EE", "Eswatini" to "SZ", "Ethiopia" to "ET", "Falkland Islands" to "FK", "Faroe Islands" to "FO",
    "Fiji" to "FJ", "Finland" to "FI", "France" to "FR", "French Guiana" to "GF", "French Polynesia" to "PF", "French Southern Territories" to "TF",
    "Gabon" to "GA", "Gambia" to "GM", "Georgia" to "GE", "Germany" to "DE", "Ghana" to "GH", "Gibraltar" to "GI", "Greece" to "GR",
    "Greenland" to "GL", "Grenada" to "GD", "Guadeloupe" to "GP", "Guam" to "GU", "Guatemala" to "GT", "Guernsey" to "GG", "Guinea" to "GN",
    "Guinea-Bissau" to "GW", "Guyana" to "GY", "Haiti" to "HT", "Heard Island and McDonald Islands" to "HM", "Honduras" to "HN", "Hong Kong" to "HK",
    "Hungary" to "HU", "Iceland" to "IS", "India" to "IN", "Indonesia" to "ID", "Iran" to "IR", "Iraq" to "IQ", "Ireland" to "IE",
    "Isle of Man" to "IM", "Israel" to "IL", "Italy" to "IT", "Ivory Coast" to "CI", "Jamaica" to "JM", "Japan" to "JP", "Jersey" to "JE",
    "Jordan" to "JO", "Kazakhstan" to "KZ", "Kenya" to "KE", "Kiribati" to "KI", "Kosovo" to "XK", "Kuwait" to "KW", "Kyrgyzstan" to "KG",
    "Laos" to "LA", "Latvia" to "LV", "Lebanon" to "LB", "Lesotho" to "LS", "Liberia" to "LR", "Libya" to "LY", "Liechtenstein" to "LI",
    "Lithuania" to "LT", "Luxembourg" to "LU", "Macao" to "MO", "Madagascar" to "MG", "Malawi" to "MW", "Malaysia" to "MY", "Maldives" to "MV",
    "Mali" to "ML", "Malta" to "MT", "Marshall Islands" to "MH", "Martinique" to "MQ", "Mauritania" to "MR", "Mauritius" to "MU", "Mayotte" to "YT",
    "Mexico" to "MX", "Micronesia" to "FM", "Moldova" to "MD", "Monaco" to "MC", "Mongolia" to "MN", "Montenegro" to "ME", "Montserrat" to "MS",
    "Morocco" to "MA", "Mozambique" to "MZ", "Myanmar" to "MM", "Namibia" to "NA", "Nauru" to "NR", "Nepal" to "NP", "Netherlands Antilles" to "AN",
    "New Caledonia" to "NC", "New Zealand" to "NZ", "Nicaragua" to "NI", "Niger" to "NE", "Nigeria" to "NG", "Niue" to "NU",
    "Norfolk Island" to "NF", "North Korea" to "KP", "North Macedonia" to "MK", "Northern Mariana Islands" to "MP", "Norway" to "NO", "Oman" to "OM",
    "Pakistan" to "PK", "Palau" to "PW", "Palestinian Territory" to "PS", "Panama" to "PA", "Papua New Guinea" to "PG", "Paraguay" to "PY",
    "Peru" to "PE", "Philippines" to "PH", "Pitcairn" to "PN", "Poland" to "PL", "Portugal" to "PT", "Puerto Rico" to "PR", "Qatar" to "QA",
    "Republic of the Congo" to "CG", "Reunion" to "RE", "Romania" to "RO", "Russia" to "RU", "Rwanda" to "RW", "Saint Barthelemy" to "BL",
    "Saint Helena" to "SH", "Saint Kitts and Nevis" to "KN", "Saint Lucia" to "LC", "Saint Martin" to "MF", "Saint Pierre and Miquelon" to "PM",
    "Saint Vincent and the Grenadines" to "VC", "Samoa" to "WS", "San Marino" to "SM", "Sao Tome and Principe" to "ST", "Saudi Arabia" to "SA",
    "Senegal" to "SN", "Serbia" to "RS", "Serbia and Montenegro" to "CS", "Seychelles" to "SC", "Sierra Leone" to "SL", "Singapore" to "SG",
    "Sint Maarten" to "SX", "Slovakia" to "SK", "Slovenia" to "SI", "Solomon Islands" to "SB", "Somalia" to "SO", "South Africa" to "ZA",
    "South Georgia and the South Sandwich Islands" to "GS", "South Korea" to "KR", "South Sudan" to "SS", "Spain" to "ES", "Sri Lanka" to "LK",
    "Sudan" to "SD", "Suriname" to "SR", "Svalbard and Jan Mayen" to "SJ", "Sweden" to "SE", "Switzerland" to "CH", "Syria" to "SY",
    "Taiwan" to "TW", "Tajikistan" to "TJ", "Tanzania" to "TZ", "Thailand" to "TH", "The Netherlands" to "NL", "Timor Leste" to "TL", "Togo" to "TG",
    "Tokelau" to "TK", "Tonga" to "TO", "Trinidad and Tobago" to "TT", "Tunisia" to "TN", "Turkey" to "TR", "Turkmenistan" to "TM",
    "Turks and Caicos Islands" to "TC", "Tuvalu" to "TV", "U.S. Virgin Islands" to "VI", "Uganda" to "UG", "Ukraine" to "UA",
    "United Arab Emirates" to "AE", "United Kingdom" to "GB", "United States" to "US", "United States Minor Outlying Islands" to "UM",
    "Uruguay" to "UY", "Uzbekistan" to "UZ", "Vanuatu" to "VU", "Vatican" to "VA", "Venezuela" to "VE", "Vietnam" to "VN",
    "Wallis and Futuna" to "WF", "Western Sahara" to "EH", "Yemen" to "YE", "Zambia" to "ZM", "Zimbabwe" to "ZW",
  )

  private val known = ConcurrentHashMap<Locale, Map<String, String>>()

  /** Every stored name with the one shown for it. Empty for English: the system words some of them differently ("Netherlands"). */
  fun names(locale: Locale): Map<String, String> = known.getOrPut(locale) {
    if (locale.language == "en" || locale.language.isEmpty()) return@getOrPut emptyMap()
    buildMap {
      for ((name, code) in codes) {
        val shown = Locale.Builder().setRegion(code).build().getDisplayCountry(locale)
        // A system without a name for it says the code.
        if (shown.isNotBlank() && shown != code) put(name, shown)
      }
    }
  }

  /** The country stored as [name], for a reader of [locale]. One that is not known stays as it is. */
  fun shown(name: String, locale: Locale): String = names(locale)[name] ?: name

  /** The place of a trip as the server writes it, "Kyoto, Japan" or "Japan", with its country as [shown]. */
  fun placeLabel(label: String, locale: Locale): String {
    val names = names(locale)
    // From the left, because one country has commas in its name.
    var start = 0
    while (true) {
      names[label.substring(start)]?.let { return label.substring(0, start) + it }
      start = label.indexOf(", ", start).takeIf { it >= 0 }?.plus(2) ?: return label
    }
  }
}
