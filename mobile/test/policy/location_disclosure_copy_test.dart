import 'dart:convert';
import 'dart:io';

import 'package:flutter_test/flutter_test.dart';
import 'package:immich_mobile/generated/codegen_loader.g.dart';

void main() {
  const englishMapDisclosure =
      'Noodle Gallery collects location data to center the map and show photos and videos from your current area, only while you use the map and never in the background. Your location is not stored, sent to your server or shared. Do you want to allow location access now?';
  const englishMapServiceDisclosure =
      'Noodle Gallery collects location data to center the map and show photos and videos from your current area, only while you use the map and never in the background. Location services must be enabled before Noodle Gallery can access your location. Your location is not stored, sent to your server or shared. Do you want to open location settings now?';
  // The wording Google Play's review asks for: what is collected, for which feature, and, for background
  // location, that it continues "even when the app is closed or not in use". Play review rejected the earlier wording (2026-04, 2026-12).
  const englishForegroundDisclosure =
      'Noodle Gallery collects location data to enable automatic server switching. Android gives apps the name of your Wi-Fi network only with location access, and Noodle Gallery uses that name to connect to your server\'s local address when you are on the Wi-Fi network you set up. If you also allow background location, this continues even when the app is closed or not in use. The Wi-Fi network name is saved only on this device. Your location is not stored, sent to your server or shared.';
  const englishBackgroundDisclosure =
      'Noodle Gallery collects location data to enable automatic server switching even when the app is closed or not in use, for example while your photos back up in the background. It reads only the name of your Wi-Fi network, to choose your server\'s local address. The Wi-Fi network name is saved only on this device. Your location is not stored, sent to your server or shared.';

  Map<String, dynamic> loadTranslations(String path) {
    final file = File(path);
    return jsonDecode(file.readAsStringSync()) as Map<String, dynamic>;
  }

  Iterable<MapEntry<String, Map<String, dynamic>>> loadAllTranslationFiles() {
    return Directory('../i18n/gallery/merged')
        .listSync()
        .whereType<File>()
        .where((file) => file.path.endsWith('.json'))
        .map((file) => MapEntry(file.path, loadTranslations(file.path)));
  }

  bool isEnglishSource(String source) =>
      source.endsWith('/en.json') || source.contains('overrides-en.json') || source.startsWith('CodegenLoader.en');

  void expectBranding(String source, String content) {
    expect(content, contains('Noodle Gallery'), reason: source);
    expect(content, isNot(contains('Immich')), reason: source);
  }

  void expectMapDisclosure(String source, String content) {
    expectBranding(source, content);
    if (isEnglishSource(source)) {
      expect(content, contains('collects location data to center the map'), reason: source);
      expect(content, contains('current area'), reason: source);
      expect(content, contains('only while you use the map and never in the background'), reason: source);
      expect(content, contains('Your location is not stored, sent to your server or shared'), reason: source);
    } else {
      expect(content, isNot(englishMapDisclosure), reason: source);
    }
  }

  void expectMapServiceDisclosure(String source, String content) {
    expectMapDisclosure(source, content);
    if (isEnglishSource(source)) {
      expect(content, contains('Location services must be enabled'), reason: source);
      expect(content, contains('open location settings'), reason: source);
    } else {
      expect(content, isNot(englishMapServiceDisclosure), reason: source);
    }
  }

  void expectAutomaticEndpointDisclosures(String source, Map<String, dynamic> translations) {
    if (translations case {'location_permission_content': final String foreground}) {
      expectBranding(source, foreground);
      if (isEnglishSource(source)) {
        expect(foreground, startsWith('Noodle Gallery collects location data to enable automatic server switching'), reason: source);
        expect(foreground, contains('Wi-Fi network'), reason: source);
        expect(foreground, contains('even when the app is closed or not in use'), reason: source);
        expect(foreground, contains('saved only on this device'), reason: source);
        expect(foreground, contains('Your location is not stored, sent to your server or shared'), reason: source);
      } else {
        expect(foreground, isNot(englishForegroundDisclosure), reason: source);
      }
    }

    if (translations case {'background_location_permission_content': final String background}) {
      expectBranding(source, background);
      if (isEnglishSource(source)) {
        expect(
          background,
          startsWith(
            'Noodle Gallery collects location data to enable automatic server switching even when the app is closed or not in use',
          ),
          reason: source,
        );
        expect(background, contains('Wi-Fi network'), reason: source);
        expect(background, contains('saved only on this device'), reason: source);
        expect(background, contains('Your location is not stored, sent to your server or shared'), reason: source);
      } else {
        expect(background, isNot(englishBackgroundDisclosure), reason: source);
      }
    }
  }

  test('map disclosures explain precise current location usage', () {
    for (final MapEntry(key: source, value: translations) in loadAllTranslationFiles()) {
      if (translations case {'map_no_location_permission_content': final String content}) {
        expectMapDisclosure(source, content);
      }
      if (translations case {'map_location_service_disabled_content': final String content}) {
        expectMapServiceDisclosure(source, content);
      }
    }
  });

  test('generated runtime map disclosures match policy requirements', () {
    for (final MapEntry(key: locale, value: translations) in CodegenLoader.mapLocales.entries) {
      if (translations case {'map_no_location_permission_content': final String content}) {
        expectMapDisclosure('CodegenLoader.$locale.map_no_location_permission_content', content);
      }
      if (translations case {'map_location_service_disabled_content': final String content}) {
        expectMapServiceDisclosure('CodegenLoader.$locale.map_location_service_disabled_content', content);
      }
    }
  });

  test('automatic endpoint disclosures explain Wi-Fi location permission usage', () {
    final translationMaps = [
      ...loadAllTranslationFiles(),
      MapEntry('../branding/i18n/overrides-en.json', loadTranslations('../branding/i18n/overrides-en.json')),
    ];

    for (final MapEntry(key: source, value: translations) in translationMaps) {
      expectAutomaticEndpointDisclosures(source, translations);
    }
  });

  test('generated runtime automatic endpoint disclosures match policy requirements', () {
    for (final MapEntry(key: locale, value: translations) in CodegenLoader.mapLocales.entries) {
      expectAutomaticEndpointDisclosures('CodegenLoader.$locale', translations);
    }
  });
}
