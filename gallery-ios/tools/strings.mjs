// Translations for the app: branded as the Flutter app's are, one catalog per locale, loaded at runtime.
// `admin` is the web's administration pages; nothing here reads it and it is a fifth of every file.
//
//   node gallery-ios/tools/strings.mjs
import { execFileSync } from 'node:child_process';
import { mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { dirname, join } from 'node:path';
import { fileURLToPath } from 'node:url';

const here = dirname(fileURLToPath(import.meta.url));
const repo = join(here, '../..');
const out = join(here, '../Sources/GalleryStrings/Generated');
const bundle = join(here, '../App/Generated');
const widgets = join(here, '../Extensions/Widgets/Generated');

/** What the widget extension says itself: the system reads its names and options from its own bundle, never the app's. */
export const WIDGET_KEYS = [
  'album', 'albums', 'all_photos', 'favorites', 'library', 'memories', 'no_assets_to_show', 'people', 'select_album', 'spaces',
  'widget_album_empty', 'widget_album_missing', 'widget_album_waiting', 'widget_caption', 'widget_caption_collection_name',
  'widget_caption_off', 'widget_caption_place_date', 'widget_from_owner', 'widget_full_color', 'widget_memories_description',
  'widget_next_photo', 'widget_on_this_day', 'widget_on_this_day_description_ios', 'widget_photo_frame_description_ios',
  'widget_photo_frame_title', 'widget_previous_photo',
  'widget_random_description_ios', 'widget_random_title_ios', 'widget_show_album_name_ios', 'widget_shuffle_photos',
  'widget_signed_out', 'widget_unreachable_ios',
  // Space pulse and Backup: what the system reads (the gallery, the settings, the control) and the messages.
  'spaces_empty_title', 'widget_all_spaces', 'widget_photos_waiting', 'widget_pulse_description', 'widget_pulse_title',
  'widget_space', 'widget_space_missing', 'backup', 'widget_backup_description', 'widget_backup_now', 'widget_backup_open_app',
  'widget_backup_title', 'widget_open_screen_ios',
  // Mosaic.
  'widget_mosaic_collection', 'widget_mosaic_description', 'widget_mosaic_title', 'widget_space_empty',
  // Person.
  'person', 'widget_person_birthday', 'widget_person_description', 'widget_person_empty', 'widget_person_missing',
  // Birthdays.
  'widget_birthdays_description', 'widget_birthdays_everyone', 'widget_birthdays_missing', 'widget_birthdays_title',
  'widget_birthdays_waiting',
  // Quick actions and the Control Center controls.
  'search', 'search_your_photos', 'widget_backup_tile', 'widget_control_memories_description_ios', 'widget_control_search_description_ios',
  'widget_control_search_ios', 'widget_control_space_description_ios', 'widget_control_space_ios', 'widget_quick_description',
  'widget_quick_title',
  // Cleanup.
  'cleanup', 'widget_cleanup_description', 'widget_cleanup_unavailable', 'widget_cleanup_waiting',
];

/** (file name, BCP-47 tag) of the locales the Flutter app offers, from its own list so the two stay equal. */
export function locales(dart) {
  const map = dart.slice(dart.indexOf('locales = {'), dart.indexOf('};'));
  return map.split('\n').flatMap((line) => {
    const m = line.match(/Locale\.fromSubtags\(languageCode: '(\w+)', scriptCode: '(\w+)'\)/) ?? line.match(/(?<!const )Locale\('(\w+)'(?:, '(\w+)')?\)/);
    if (!m) return [];
    const parts = m.slice(1).filter(Boolean);
    return [[parts.join('_'), parts.join('-')]];
  });
}

/**
 * Locales App Store Connect does not recognise as a localisation folder (ITMS-90176). The app still offers them from its
 * own catalogs; the system's folders, the permission texts and the widgets, leave them out and fall back to English.
 */
const UNRECOGNISED = new Set(['kxm']);

export function systemRecognises(tag) {
  return !UNRECOGNISED.has(tag);
}

export function flatten(json) {
  const all = {};
  const walk = (prefix, node) => {
    if (typeof node === 'string') all[prefix] = node;
    else for (const [k, v] of Object.entries(node)) walk(prefix ? `${prefix}.${k}` : k, v);
  };
  walk('', json);
  return Object.fromEntries(Object.entries(all).filter(([k]) => k.split('.')[0] !== 'admin').sort(([a], [b]) => (a < b ? -1 : 1)));
}

/** What the system says when it asks for a permission. A locale without one gets the English of project.yml. */
export const PERMISSIONS = {
  NSPhotoLibraryUsageDescription: 'ios_photos_permission',
  NSPhotoLibraryAddUsageDescription: 'ios_photos_add_permission',
  NSLocalNetworkUsageDescription: 'ios_local_network_permission',
  NSFaceIDUsageDescription: 'ios_face_id_permission',
  NSLocationWhenInUseUsageDescription: 'ios_location_permission',
};

/** Every key, in English where the locale has none: a table that lacks a key shows the key, it does not ask English. */
export function widgetStrings(values, english) {
  const quote = (text) => `"${text.replace(/[\\"]/g, '\\$&').replace(/\n/g, '\\n')}"`;
  return WIDGET_KEYS.map((key) => `${quote(key)} = ${quote(values[key] ?? english[key])};\n`).join('');
}

export function infoPlist(values) {
  const quote = (text) => `"${text.replace(/[\\"]/g, '\\$&').replace(/\n/g, '\\n')}"`;
  return Object.entries(PERMISSIONS)
    .filter(([, key]) => values[key])
    .map(([name, key]) => `${name} = ${quote(values[key])};\n`)
    .join('');
}

const LETTER = { zero: 'z', one: 'o', two: 't', few: 'f', many: 'm', other: 'x' };

/** Categories of 0 to 1999 as letters, the form of round millions last. Larger numbers repeat by their last three digits. */
export function plurals(tag, type) {
  const rules = new Intl.PluralRules(tag, { type });
  const letter = (n) => LETTER[rules.select(n)];
  const small = Array.from({ length: 2000 }, (_, n) => letter(n)).join('');
  const million = letter(1_000_000);
  const of = (n) => (n > 0 && n % 1_000_000 === 0 ? million : n < 2000 ? small[n] : small[1000 + (n % 1000)]);
  const check = (n) => {
    if (of(n) !== letter(n)) throw new Error(`${tag} ${type}: ${n} is ${letter(n)}, not ${of(n)}`);
  };
  for (let n = 0; n < 12_000; n++) check(n);
  for (const n of [100_000, 100_001, 123_456, 999_999, 1_000_000, 1_000_001, 1_500_000, 2_000_000, 3_000_000]) check(n);
  return small + million;
}

function main() {
  const branded = mkdtempSync(join(tmpdir(), 'gallery-i18n-'));
  try {
    execFileSync(join(repo, 'gallery-android/tools/brand-i18n.sh'), [branded], { stdio: 'inherit' });
    const read = (name) => flatten(JSON.parse(readFileSync(join(branded, `${name}.json`), 'utf8')));
    const english = read('en');
    const keys = Object.keys(english);
    const list = locales(readFileSync(join(repo, 'mobile/lib/constants/locales.dart'), 'utf8'));
    if (list.length < 50) throw new Error(`read only ${list.length} locales`);
    const identifiers = keys.map((k) => k.replace(/[^A-Za-z0-9_]/g, '_').replace(/^(?=[0-9])/, '_'));
    if (new Set(identifiers).size !== keys.length) throw new Error('keys that differ only in punctuation');
    rmSync(out, { recursive: true, force: true });
    mkdirSync(join(out, 'strings'), { recursive: true });
    rmSync(bundle, { recursive: true, force: true });
    rmSync(widgets, { recursive: true, force: true });
    const missing = WIDGET_KEYS.filter((key) => !english[key]);
    if (missing.length) throw new Error(`widget keys not in en.json: ${missing}`);
    const rules = {};
    for (const [file, tag] of list) {
      const values = read(file);
      writeFileSync(join(out, 'strings', `${tag}.json`), JSON.stringify(keys.map((k) => values[k] ?? null)));
      rules[tag] = [plurals(tag, 'cardinal'), plurals(tag, 'ordinal')];
      if (!systemRecognises(tag)) continue;
      const permissions = infoPlist(values);
      if (permissions) {
        mkdirSync(join(bundle, `${tag}.lproj`), { recursive: true });
        writeFileSync(join(bundle, `${tag}.lproj`, 'InfoPlist.strings'), permissions);
      }
      mkdirSync(join(widgets, `${tag}.lproj`), { recursive: true });
      writeFileSync(join(widgets, `${tag}.lproj`, 'Localizable.strings'), widgetStrings(values, english));
    }
    writeFileSync(join(out, 'strings', 'plurals.json'), JSON.stringify(rules));
    writeFileSync(join(out, 'strings', 'locales.json'), JSON.stringify(list.map(([, tag]) => tag)));
    // The keys by position, for what names its strings as data (search's widget catalogue): `S.named`.
    writeFileSync(join(out, 'strings', 'keys.json'), JSON.stringify(keys));
    writeFileSync(
      join(out, 'S.swift'),
      '// Generated from i18n/en.json by gallery-ios/tools/strings.mjs.\n\n' +
        '/// Every translated string. A key that is gone from en.json does not compile.\npublic enum S {\n' +
        identifiers.map((id, i) => `  public static let \`${id}\` = StringKey(${i})`).join('\n') +
        `\n\n  public static let count = ${keys.length}\n}\n`,
    );
  } finally {
    rmSync(branded, { recursive: true, force: true });
  }
}

if (process.argv[1] === fileURLToPath(import.meta.url)) main();
