import 'dart:convert';

import 'package:hooks_riverpod/hooks_riverpod.dart';
import 'package:immich_mobile/providers/api.provider.dart';
import 'package:immich_mobile/services/api.service.dart';
import 'package:openapi/api.dart';

/// One Space as the super-administration list reports it (`GET /gallery/super-administration/spaces`).
class SuperAdministrationSpace {
  final String id;
  final String name;
  final String? ownerName;
  final int memberCount;
  final bool isMember;

  const SuperAdministrationSpace({
    required this.id,
    required this.name,
    required this.ownerName,
    required this.memberCount,
    required this.isMember,
  });

  factory SuperAdministrationSpace.fromJson(Map<String, dynamic> json) => SuperAdministrationSpace(
    id: json['id'] as String,
    name: json['name'] as String? ?? '',
    ownerName: json['ownerName'] as String?,
    memberCount: switch (json['memberCount']) {
      final num count => count.toInt(),
      final String count => int.tryParse(count) ?? 0,
      _ => 0,
    },
    isMember: json['isMember'] == true,
  );
}

final superAdministrationRepositoryProvider = Provider(
  (ref) => SuperAdministrationRepository(ref.watch(apiServiceProvider)),
);

/// The super-administration endpoints the app reads. They are excluded from the OpenAPI spec (the web app and this
/// client are their only callers), so they go through `invokeAPI`, which still applies authentication, the base path
/// and the `x-gallery-app` header.
///
/// Every read fails closed: a server that predates the role answers 404, a non-administrator 403, and both read as
/// "not a super-administrator" / "no Spaces", never as an error (specs/2026-11-22-super-administrator-design.md,
/// "Mixed versions").
class SuperAdministrationRepository {
  final ApiService _apiService;

  const SuperAdministrationRepository(this._apiService);

  Future<Object?> _get(String path) async {
    final response = await _apiService.apiClient.invokeAPI(
      '/gallery/super-administration/$path',
      'GET',
      const <QueryParam>[],
      null,
      <String, String>{},
      <String, String>{},
      null,
    );
    if (response.statusCode >= 400 || response.bodyBytes.isEmpty) {
      return null;
    }
    return jsonDecode(utf8.decode(response.bodyBytes));
  }

  /// Whether the signed-in account holds the super-administrator role.
  Future<bool> isSuperAdministrator() async {
    try {
      final body = await _get('status');
      return body is Map && body['available'] == true;
    } catch (_) {
      return false;
    }
  }

  /// Every Space on the server, with whether the signed-in account is a member of it.
  Future<List<SuperAdministrationSpace>> spaces() async {
    try {
      final body = await _get('spaces');
      if (body is! List) {
        return const [];
      }
      return [
        for (final entry in body)
          if (entry is Map<String, dynamic> && entry['id'] is String) SuperAdministrationSpace.fromJson(entry),
      ];
    } catch (_) {
      return const [];
    }
  }
}
