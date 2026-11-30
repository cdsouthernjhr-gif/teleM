// User playlist parser. Pure Dart.
//
// Supported formats (auto-detected):
//   * M3U / M3U8  (#EXTM3U, #EXTINF with tvg-name, tvg-logo, group-title)
//   * PLS         ([playlist], FileN=, TitleN=)
//   * XSPF        (<playlist><trackList><track><location>…)
//   * JSON        ([{name,url,group,logo}], {"channels":[…]}, or this app's
//                  channels.json layout)
//   * Plain text  (one URL per line, or "name,url" / "name|url")
//
// Rules for these personal playlists:
//   * HTTP and HTTPS links are accepted, any host.
//   * Per-entry headers are kept and sent when playing:
//       #EXTVLCOPT:http-referrer= / http-user-agent= / http-origin=
//       #EXTHTTP:{"Referer": "...", "User-Agent": "..."}
//       url|Referer=...&User-Agent=...   (Kodi style)
//   * Entries that need DRM licence keys (#KODIPROP …license_key / ClearKey /
//     Widevine) are skipped: MY ASEAN TV does not bypass DRM.

import 'dart:convert';

import '../core/url_policy.dart';

typedef _Add = void Function(String name, String url,
    {String group, String logo, bool drm, Map<String, String> headers});

enum PlaylistFormat { m3u, pls, xspf, json, text, unknown }

class PlaylistEntry {
  PlaylistEntry({required this.name, required this.url, this.group = '', this.logo = '', this.headers = const {}});

  final String name;
  final String url;
  final String group;
  final String logo;
  final Map<String, String> headers;

  PlaylistEntry copyWith({String? name, String? url, String? group, String? logo, Map<String, String>? headers}) =>
      PlaylistEntry(
        name: name ?? this.name,
        url: url ?? this.url,
        group: group ?? this.group,
        logo: logo ?? this.logo,
        headers: headers ?? this.headers,
      );

  Map<String, dynamic> toJson() => {
        'name': name,
        'url': url,
        if (group.isNotEmpty) 'group': group,
        if (logo.isNotEmpty) 'logo': logo,
        if (headers.isNotEmpty) 'headers': headers,
      };

  static PlaylistEntry? fromJson(Object? j) {
    if (j is! Map) return null;
    final url = (j['url'] ?? j['stream_url'] ?? j['link'] ?? j['src'] ?? '').toString().trim();
    if (url.isEmpty) return null;
    final name = (j['name'] ?? j['title'] ?? j['channel'] ?? '').toString().trim();
    final h = <String, String>{};
    final rawHeaders = j['headers'];
    if (rawHeaders is Map) rawHeaders.forEach((k, v) => h[k.toString()] = v.toString());
    for (final k in ['referer', 'referrer', 'user_agent', 'user-agent', 'origin']) {
      final v = j[k];
      if (v != null && v.toString().isNotEmpty) h[PlaylistParser.headerName(k)] = v.toString();
    }
    return PlaylistEntry(
      headers: h,
      name: name.isEmpty ? _nameFromUrl(url) : name,
      url: url,
      group: (j['group'] ?? j['group-title'] ?? j['category'] ?? '').toString().trim(),
      logo: (j['logo'] ?? j['tvg-logo'] ?? j['icon'] ?? '').toString().trim(),
    );
  }
}

class ParseResult {
  ParseResult(this.format);

  final PlaylistFormat format;
  final List<PlaylistEntry> entries = [];
  int skippedDrm = 0;
  int skippedInvalid = 0;
  int skippedDuplicate = 0;

  /// Entries that carry custom HTTP headers (Referer/User-Agent/…).
  int withHeaders = 0;

  int get skipped => skippedDrm + skippedInvalid + skippedDuplicate;
}

String _nameFromUrl(String url) {
  final u = Uri.tryParse(url);
  if (u == null) return url;
  final segs = u.pathSegments.where((s) => s.isNotEmpty).toList();
  if (segs.isEmpty) return u.host;
  final last = segs.last.replaceAll(RegExp(r'\.(m3u8?|mpd|mp4|ts)$', caseSensitive: false), '');
  return last.isEmpty || last == 'index' || last == 'playlist' || last == 'master'
      ? (segs.length > 1 ? segs[segs.length - 2] : u.host)
      : last;
}

class PlaylistParser {
  static const int maxEntries = 5000;

  /// Normalises header names from playlist options.
  static String headerName(String k) {
    switch (k.toLowerCase().replaceAll('_', '-')) {
      case 'referer':
      case 'referrer':
      case 'http-referrer':
      case 'http-referer':
        return 'Referer';
      case 'user-agent':
      case 'http-user-agent':
        return 'User-Agent';
      case 'origin':
      case 'http-origin':
        return 'Origin';
      default:
        return k;
    }
  }

  /// Parses "Referer=a&User-Agent=b" (Kodi pipe suffix).
  static Map<String, String> _pipeHeaders(String s) {
    final out = <String, String>{};
    for (final part in s.split('&')) {
      final i = part.indexOf('=');
      if (i <= 0) continue;
      out[headerName(part.substring(0, i).trim())] = Uri.decodeComponent(part.substring(i + 1).trim());
    }
    return out;
  }

  static PlaylistFormat detect(String text) {
    final t = text.replaceFirst('﻿', '').trimLeft();
    if (t.startsWith('#EXTM3U') || t.contains('\n#EXTINF') || t.startsWith('#EXTINF')) return PlaylistFormat.m3u;
    if (t.toLowerCase().startsWith('[playlist]')) return PlaylistFormat.pls;
    if (t.startsWith('<?xml') || t.startsWith('<playlist')) {
      return t.contains('<trackList') || t.contains('<tracklist') ? PlaylistFormat.xspf : PlaylistFormat.unknown;
    }
    if (t.startsWith('{') || t.startsWith('[')) return PlaylistFormat.json;
    if (RegExp(r'https?://', caseSensitive: false).hasMatch(t)) return PlaylistFormat.text;
    return PlaylistFormat.unknown;
  }

  static ParseResult parse(String text) {
    final format = detect(text);
    final r = ParseResult(format);
    final seen = <String>{};

    void add(String name, String url,
        {String group = '', String logo = '', bool drm = false, Map<String, String> headers = const {}}) {
      url = url.trim();
      if (drm) {
        r.skippedDrm++;
        return;
      }
      if (url.isEmpty) {
        r.skippedInvalid++;
        return;
      }
      final problem = UrlPolicy.userContentProblem(url);
      if (problem != null) {
        r.skippedInvalid++;
        return;
      }
      if (!seen.add(url)) {
        r.skippedDuplicate++;
        return;
      }
      if (r.entries.length >= maxEntries) {
        r.skippedInvalid++;
        return;
      }
      if (headers.isNotEmpty) r.withHeaders++;
      final n = name.trim();
      final l = logo.trim();
      r.entries.add(PlaylistEntry(
        name: n.isEmpty ? _nameFromUrl(url) : n,
        url: url,
        group: group.trim(),
        logo: UrlPolicy.userContentProblem(l) == null ? l : '',
        headers: Map.unmodifiable(headers),
      ));
    }

    switch (format) {
      case PlaylistFormat.m3u:
        _parseM3u(text, add);
        break;
      case PlaylistFormat.pls:
        _parsePls(text, add);
        break;
      case PlaylistFormat.xspf:
        _parseXspf(text, add);
        break;
      case PlaylistFormat.json:
        _parseJson(text, add, r);
        break;
      case PlaylistFormat.text:
        _parseText(text, add);
        break;
      case PlaylistFormat.unknown:
        break;
    }
    return r;
  }

  static String _attr(String line, String key) {
    final m = RegExp('$key="([^"]*)"', caseSensitive: false).firstMatch(line);
    return m?.group(1)?.trim() ?? '';
  }

  static void _parseM3u(String text, _Add add) {
    String? info;
    var drm = false;
    var headers = <String, String>{};
    var groupFromExtgrp = '';
    for (final raw in const LineSplitter().convert(text)) {
      final line = raw.trim();
      if (line.isEmpty) continue;
      if (line.startsWith('#EXTINF')) {
        info = line;
        drm = false;
        headers = <String, String>{};
        groupFromExtgrp = '';
        continue;
      }
      if (line.startsWith('#KODIPROP')) {
        final l = line.toLowerCase();
        if (l.contains('license_key') || l.contains('license_type') || l.contains('clearkey') ||
            l.contains('widevine')) {
          drm = true;
        }
        continue;
      }
      if (line.startsWith('#EXTVLCOPT:')) {
        final opt = line.substring(11);
        final i = opt.indexOf('=');
        if (i > 0) {
          final key = opt.substring(0, i).trim().toLowerCase();
          if (key.startsWith('http-')) headers[headerName(key)] = opt.substring(i + 1).trim();
        }
        continue;
      }
      if (line.startsWith('#EXTHTTP:')) {
        try {
          final j = jsonDecode(line.substring(9));
          if (j is Map) j.forEach((k, v) => headers[headerName(k.toString())] = v.toString());
        } catch (_) {}
        continue;
      }
      if (line.startsWith('#EXTGRP:')) {
        groupFromExtgrp = line.substring(8).trim();
        continue;
      }
      if (line.startsWith('#')) continue;
      // A URL line.
      var name = '';
      var group = groupFromExtgrp;
      var logo = '';
      if (info != null) {
        final comma = _lastTopLevelComma(info);
        name = comma >= 0 ? info.substring(comma + 1).trim() : '';
        if (name.isEmpty) name = _attr(info, 'tvg-name');
        final g = _attr(info, 'group-title');
        if (g.isNotEmpty) group = g.split(';').first.trim();
        logo = _attr(info, 'tvg-logo');
      }
      // Kodi-style "url|User-Agent=…" header suffix: keep the URL, drop headers.
      var url = line;
      final pipe = url.indexOf('|');
      if (pipe > 0) {
        headers.addAll(_pipeHeaders(url.substring(pipe + 1)));
        url = url.substring(0, pipe);
      }
      add(name, url, group: group, logo: logo, drm: drm, headers: headers);
      info = null;
      drm = false;
      headers = <String, String>{};
    }
  }

  /// Index of the comma that separates attributes from the display name,
  /// ignoring commas inside quoted attribute values.
  static int _lastTopLevelComma(String s) {
    var inQuote = false;
    var idx = -1;
    for (var i = 0; i < s.length; i++) {
      final c = s[i];
      if (c == '"') inQuote = !inQuote;
      if (c == ',' && !inQuote) {
        idx = i;
        break; // first unquoted comma after #EXTINF:-1 attrs
      }
    }
    return idx;
  }

  static void _parsePls(String text, _Add add) {
    final files = <int, String>{};
    final titles = <int, String>{};
    for (final raw in const LineSplitter().convert(text)) {
      final m = RegExp(r'^(File|Title)(\d+)\s*=\s*(.*)$', caseSensitive: false).firstMatch(raw.trim());
      if (m == null) continue;
      final n = int.parse(m.group(2)!);
      (m.group(1)!.toLowerCase() == 'file' ? files : titles)[n] = m.group(3)!.trim();
    }
    final keys = files.keys.toList()..sort();
    for (final k in keys) {
      add(titles[k] ?? '', files[k]!);
    }
  }

  static String _xmlUnescape(String s) => s
      .replaceAll('&lt;', '<')
      .replaceAll('&gt;', '>')
      .replaceAll('&quot;', '"')
      .replaceAll('&apos;', "'")
      .replaceAll('&amp;', '&')
      .trim();

  static String _tag(String block, String tag) {
    final m = RegExp('<$tag>(.*?)</$tag>', dotAll: true, caseSensitive: false).firstMatch(block);
    return m == null ? '' : _xmlUnescape(m.group(1)!);
  }

  static void _parseXspf(String text, _Add add) {
    for (final m in RegExp(r'<track>(.*?)</track>', dotAll: true, caseSensitive: false).allMatches(text)) {
      final b = m.group(1)!;
      add(_tag(b, 'title'), _tag(b, 'location'), group: _tag(b, 'album'), logo: _tag(b, 'image'));
    }
  }

  static void _parseJson(String text, _Add add,
      ParseResult r) {
    Object? data;
    try {
      data = jsonDecode(text);
    } catch (_) {
      r.skippedInvalid++;
      return;
    }
    void addItem(Object? item, String groupFallback) {
      if (item is! Map) {
        r.skippedInvalid++;
        return;
      }
      final hasDrm = item.containsKey('drm') || item.containsKey('license_key') || item.containsKey('clearkey');
      final e = PlaylistEntry.fromJson(item);
      if (e == null) {
        r.skippedInvalid++;
        return;
      }
      add(e.name, e.url,
          group: e.group.isEmpty ? groupFallback : e.group, logo: e.logo, drm: hasDrm, headers: e.headers);
    }

    if (data is List) {
      for (final i in data) {
        addItem(i, '');
      }
    } else if (data is Map) {
      if (data['channels'] is List) {
        for (final i in data['channels'] as List) {
          addItem(i, '');
        }
      } else if (data['countries'] is List) {
        // This app's channels.json layout.
        for (final g in data['countries'] as List) {
          if (g is! Map) continue;
          final gname = (g['name'] ?? g['code'] ?? '').toString();
          for (final c in (g['channels'] as List?) ?? const []) {
            if (c is Map && (c['stream_url'] ?? '').toString().isEmpty) continue;
            addItem(c, gname);
          }
        }
      } else {
        r.skippedInvalid++;
      }
    }
  }

  static void _parseText(String text, _Add add) {
    for (final raw in const LineSplitter().convert(text)) {
      final line = raw.trim();
      if (line.isEmpty || line.startsWith('#') || line.startsWith('//')) continue;
      final m = RegExp(r'(https?://\S+)', caseSensitive: false).firstMatch(line);
      if (m == null) continue;
      var url = m.group(1)!;
      var headers = const <String, String>{};
      final pipe = url.indexOf('|');
      if (pipe > 0) {
        headers = _pipeHeaders(url.substring(pipe + 1));
        url = url.substring(0, pipe);
      }
      var name = line.substring(0, m.start).trim();
      name = name.replaceAll(RegExp(r'[,|;:\-\s]+$'), '').trim();
      add(name, url, headers: headers);
    }
  }
}
