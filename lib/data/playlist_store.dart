// User playlists ("Playlist Saya"): stored on the device only, never uploaded.

import 'dart:async';
import 'dart:convert';

import 'package:http/http.dart' as http;

import '../core/diagnostics.dart';
import '../core/url_policy.dart';
import 'database_repository.dart' show CacheStore;
import 'models.dart';
import 'playlist_parser.dart';

/// Country code used for channels that come from user playlists.
const String kUserPlaylistCountry = 'PL';

class UserPlaylist {
  UserPlaylist({
    required this.id,
    required this.name,
    this.sourceUrl = '',
    List<PlaylistEntry>? entries,
    DateTime? updatedAt,
    this.format = '',
  })  : entries = entries ?? [],
        updatedAt = updatedAt ?? DateTime.now();

  final String id;
  String name;

  /// HTTPS URL the playlist was imported from; empty for a manual/pasted list.
  String sourceUrl;
  List<PlaylistEntry> entries;
  DateTime updatedAt;
  String format;

  bool get isRemote => sourceUrl.isNotEmpty;

  Map<String, dynamic> toJson() => {
        'id': id,
        'name': name,
        if (sourceUrl.isNotEmpty) 'source_url': sourceUrl,
        'format': format,
        'updated_at': updatedAt.toIso8601String(),
        'entries': entries.map((e) => e.toJson()).toList(),
      };

  static UserPlaylist? fromJson(Object? j) {
    if (j is! Map || j['id'] == null) return null;
    return UserPlaylist(
      id: j['id'].toString(),
      name: (j['name'] ?? 'Playlist').toString(),
      sourceUrl: (j['source_url'] ?? '').toString(),
      format: (j['format'] ?? '').toString(),
      updatedAt: DateTime.tryParse((j['updated_at'] ?? '').toString()),
      entries: ((j['entries'] as List?) ?? const [])
          .map(PlaylistEntry.fromJson)
          .whereType<PlaylistEntry>()
          .toList(),
    );
  }

  /// Infers the stream type from the URL (defaults to HLS for live TV).
  static StreamType typeFor(String url) {
    final p = (Uri.tryParse(url)?.path ?? url).toLowerCase();
    if (p.endsWith('.mpd')) return StreamType.dash;
    if (p.endsWith('.mp4') || p.endsWith('.m4v')) return StreamType.mp4;
    return StreamType.hls;
  }

  /// Stable id derived from the URL so favourites/history survive edits that
  /// reorder or delete other entries.
  static String channelId(String playlistId, String url) {
    var h = 0x811c9dc5;
    for (final c in url.codeUnits) {
      h = ((h ^ c) * 0x01000193) & 0xffffffff;
    }
    return 'pl_${playlistId}_${h.toRadixString(36)}';
  }

  /// Playlist id encoded in a user channel id, or null.
  static String? playlistIdOf(String channelId) {
    if (!channelId.startsWith('pl_')) return null;
    final rest = channelId.substring(3);
    final i = rest.lastIndexOf('_');
    return i <= 0 ? null : rest.substring(0, i);
  }

  List<Channel> toChannels() {
    final used = <String>{};
    return [
        for (var i = 0; i < entries.length; i++)
          Channel(
            id: () {
              var cid = channelId(id, entries[i].url);
              if (!used.add(cid)) {
                cid = '$cid$i';
                used.add(cid);
              }
              return cid;
            }(),
            name: entries[i].name,
            countryCode: kUserPlaylistCountry,
            provider: name,
            type: 'Playlist',
            category: entries[i].group.isEmpty ? 'playlist' : entries[i].group,
            streamType: typeFor(entries[i].url),
            streamUrl: entries[i].url,
            httpHeaders: entries[i].headers,
            notes: 'User playlist entry',
          ),
      ];
  }
}

class PlaylistImportResult {
  PlaylistImportResult({this.playlist, required this.parse, this.error});
  final UserPlaylist? playlist;
  final ParseResult parse;
  final String? error;
  bool get ok => error == null && playlist != null;
}

class PlaylistStore {
  PlaylistStore({required this.cache, required this.client, this.maxBytes = 3 * 1024 * 1024});

  final CacheStore cache;
  final http.Client client;
  final int maxBytes;
  final List<UserPlaylist> playlists = [];

  Future<void> load() async {
    playlists.clear();
    final s = await cache.read();
    if (s == null) return;
    try {
      final j = jsonDecode(s);
      for (final p in (j is Map ? j['playlists'] as List? : null) ?? const []) {
        final pl = UserPlaylist.fromJson(p);
        if (pl != null) playlists.add(pl);
      }
    } catch (e) {
      diag.warn('playlist', 'store corrupt: ${e.runtimeType}');
    }
  }

  Future<void> save() => cache.write(jsonEncode({'version': 1, 'playlists': playlists.map((p) => p.toJson()).toList()}));

  UserPlaylist? byId(String id) {
    for (final p in playlists) {
      if (p.id == id) return p;
    }
    return null;
  }

  String _newId() {
    final base = DateTime.now().microsecondsSinceEpoch.toRadixString(36);
    var id = base;
    var n = 0;
    while (byId(id) != null) {
      id = '$base${n++}';
    }
    return id;
  }

  /// Downloads a playlist over HTTPS with a size limit.
  Future<String> fetchText(String url) async {
    final problem = UrlPolicy.userContentProblem(url);
    if (problem != null) throw FormatException('url:$problem');
    final resp = await client.send(http.Request('GET', Uri.parse(url))).timeout(const Duration(seconds: 20));
    if (resp.statusCode != 200) {
      await resp.stream.drain<void>();
      throw FormatException('http:${resp.statusCode}');
    }
    final bytes = <int>[];
    await for (final chunk in resp.stream.timeout(const Duration(seconds: 20))) {
      bytes.addAll(chunk);
      if (bytes.length > maxBytes) throw const FormatException('too_large');
    }
    return utf8.decode(bytes, allowMalformed: true);
  }

  /// Creates a playlist from a URL or from pasted text.
  Future<PlaylistImportResult> add({required String name, String url = '', String text = ''}) async {
    String content = text;
    url = url.trim();
    if (url.isNotEmpty) {
      try {
        content = await fetchText(url);
      } catch (e) {
        return PlaylistImportResult(parse: ParseResult(PlaylistFormat.unknown), error: _err(e));
      }
    }
    final parsed = PlaylistParser.parse(content);
    if (parsed.format == PlaylistFormat.unknown) {
      return PlaylistImportResult(parse: parsed, error: 'unknown_format');
    }
    final pl = UserPlaylist(
      id: _newId(),
      name: name.trim().isEmpty ? (url.isEmpty ? 'Playlist' : Uri.parse(url).host) : name.trim(),
      sourceUrl: url,
      entries: parsed.entries,
      format: parsed.format.name,
    );
    playlists.add(pl);
    await save();
    diag.info('playlist', 'added "${pl.name}" ${parsed.format.name}: ${pl.entries.length} entries, '
        'skipped drm=${parsed.skippedDrm} invalid=${parsed.skippedInvalid}, with headers=${parsed.withHeaders}');
    return PlaylistImportResult(playlist: pl, parse: parsed);
  }

  /// Re-downloads a remote playlist; keeps the old entries on failure.
  Future<PlaylistImportResult> refresh(String id) async {
    final pl = byId(id);
    if (pl == null || !pl.isRemote) {
      return PlaylistImportResult(parse: ParseResult(PlaylistFormat.unknown), error: 'not_remote');
    }
    try {
      final parsed = PlaylistParser.parse(await fetchText(pl.sourceUrl));
      if (parsed.format == PlaylistFormat.unknown) {
        return PlaylistImportResult(parse: parsed, error: 'unknown_format', playlist: pl);
      }
      pl
        ..entries = parsed.entries
        ..format = parsed.format.name
        ..updatedAt = DateTime.now();
      await save();
      return PlaylistImportResult(playlist: pl, parse: parsed);
    } catch (e) {
      return PlaylistImportResult(parse: ParseResult(PlaylistFormat.unknown), error: _err(e), playlist: pl);
    }
  }

  Future<void> rename(String id, String name, {String? sourceUrl}) async {
    final pl = byId(id);
    if (pl == null) return;
    if (name.trim().isNotEmpty) pl.name = name.trim();
    if (sourceUrl != null) pl.sourceUrl = sourceUrl.trim();
    pl.updatedAt = DateTime.now();
    await save();
  }

  Future<void> remove(String id) async {
    playlists.removeWhere((p) => p.id == id);
    await save();
  }

  /// Validates a single entry typed by the user. Returns an error code or null.
  static String? entryProblem(String url) {
    return UrlPolicy.userContentProblem(url.trim());
  }

  Future<String?> addEntry(String id, PlaylistEntry e) async {
    final pl = byId(id);
    if (pl == null) return 'not_found';
    final p = entryProblem(e.url);
    if (p != null) return p;
    pl.entries.add(e.copyWith(url: e.url.trim(), name: e.name.trim().isEmpty ? e.url.trim() : e.name.trim()));
    pl.updatedAt = DateTime.now();
    await save();
    return null;
  }

  Future<String?> updateEntry(String id, int index, PlaylistEntry e) async {
    final pl = byId(id);
    if (pl == null || index < 0 || index >= pl.entries.length) return 'not_found';
    final p = entryProblem(e.url);
    if (p != null) return p;
    pl.entries[index] = e.copyWith(url: e.url.trim(), name: e.name.trim().isEmpty ? e.url.trim() : e.name.trim());
    pl.updatedAt = DateTime.now();
    await save();
    return null;
  }

  Future<void> removeEntry(String id, int index) async {
    final pl = byId(id);
    if (pl == null || index < 0 || index >= pl.entries.length) return;
    pl.entries.removeAt(index);
    pl.updatedAt = DateTime.now();
    await save();
  }

  static String _err(Object e) {
    if (e is FormatException) return e.message;
    if (e is TimeoutException) return 'timeout';
    return 'network';
  }
}
