import 'dart:convert';

import 'package:flutter_test/flutter_test.dart';
import 'package:http/http.dart' as http;
import 'package:http/testing.dart';
import 'package:my_asean_tv/core/url_policy.dart';
import 'package:my_asean_tv/data/database_repository.dart';
import 'package:my_asean_tv/data/models.dart';
import 'package:my_asean_tv/data/playlist_parser.dart';
import 'package:my_asean_tv/data/playlist_store.dart';
import 'package:my_asean_tv/services/playback_plan.dart';

const m3u = '''#EXTM3U x-tvg-url="https://epg.example.com/a.xml"
#EXTINF:-1 tvg-id="a" tvg-name="Alpha" tvg-logo="https://img.example.com/a.png" group-title="News",Alpha News
https://s.example.com/a/index.m3u8
#EXTINF:-1 group-title="Sport;HOT",Bravo, The Sport Channel
#EXTVLCOPT:http-referrer=https://site.example.com/
#EXTVLCOPT:http-user-agent=TestAgent/1.0
http://plain.example.com/b.m3u8
#EXTINF:-1,Charlie
#EXTHTTP:{"Origin":"https://o.example.com"}
https://s.example.com/c.mpd|Referer=https%3A%2F%2Fr.example.com%2F&User-Agent=UA2
#EXTINF:-1 group-title="Pay",Paid DRM
#KODIPROP:inputstream.adaptive.license_type=clearkey
#KODIPROP:inputstream.adaptive.license_key=aa:bb
https://pay.example.com/x.mpd
#EXTINF:-1,Duplicate
https://s.example.com/a/index.m3u8
#EXTINF:-1,Bad
ftp://files.example.com/x.ts
''';

void main() {
  group('PlaylistParser formats', () {
    test('M3U: names, groups, logos, headers, http allowed, DRM skipped', () {
      final r = PlaylistParser.parse(m3u);
      expect(r.format, PlaylistFormat.m3u);
      expect(r.entries.map((e) => e.name), ['Alpha News', 'Bravo, The Sport Channel', 'Charlie']);
      final a = r.entries[0];
      expect(a.group, 'News');
      expect(a.logo, 'https://img.example.com/a.png');
      expect(a.headers, isEmpty);
      final b = r.entries[1];
      expect(b.url, 'http://plain.example.com/b.m3u8');
      expect(b.group, 'Sport');
      expect(b.headers, {'Referer': 'https://site.example.com/', 'User-Agent': 'TestAgent/1.0'});
      final c = r.entries[2];
      expect(c.url, 'https://s.example.com/c.mpd');
      expect(c.headers, {'Origin': 'https://o.example.com', 'Referer': 'https://r.example.com/', 'User-Agent': 'UA2'});
      expect(r.skippedDrm, 1);
      expect(r.skippedDuplicate, 1);
      expect(r.skippedInvalid, 1);
      expect(r.withHeaders, 2);
    });

    test('PLS', () {
      final r = PlaylistParser.parse('[playlist]\nFile1=https://a.example.com/1.m3u8\nTitle1=One\n'
          'File2=http://a.example.com/2.m3u8\nNumberOfEntries=2\n');
      expect(r.format, PlaylistFormat.pls);
      expect(r.entries.map((e) => '${e.name}|${e.url}'),
          ['One|https://a.example.com/1.m3u8', '2|http://a.example.com/2.m3u8']);
    });

    test('XSPF', () {
      final r = PlaylistParser.parse('<?xml version="1.0"?><playlist version="1"><trackList>'
          '<track><title>X &amp; Y</title><location>https://x.example.com/live.m3u8</location><album>Grp</album></track>'
          '</trackList></playlist>');
      expect(r.format, PlaylistFormat.xspf);
      expect(r.entries.single.name, 'X & Y');
      expect(r.entries.single.group, 'Grp');
    });

    test('JSON: list, {channels}, and this app\'s channels.json', () {
      final list = PlaylistParser.parse(jsonEncode([
        {'name': 'J1', 'url': 'https://j.example.com/1.m3u8', 'group': 'G', 'referer': 'https://ref.example.com/'},
        {'title': 'J2', 'stream_url': 'https://j.example.com/2.m3u8'},
        {'name': 'DRM', 'url': 'https://j.example.com/3.mpd', 'drm': {'clearkey': 'x'}},
      ]));
      expect(list.format, PlaylistFormat.json);
      expect(list.entries.map((e) => e.name), ['J1', 'J2']);
      expect(list.entries.first.headers, {'Referer': 'https://ref.example.com/'});
      expect(list.skippedDrm, 1);
      final wrapped = PlaylistParser.parse(jsonEncode({
        'channels': [
          {'name': 'W', 'url': 'https://w.example.com/w.m3u8'}
        ]
      }));
      expect(wrapped.entries.single.name, 'W');
      final app = PlaylistParser.parse(jsonEncode({
        'countries': [
          {
            'code': 'MY',
            'name': 'Malaysia',
            'channels': [
              {'name': 'TV1', 'stream_url': 'https://cdn.example.com/tv1.m3u8'},
              {'name': 'NoStream', 'stream_url': ''},
            ]
          }
        ]
      }));
      expect(app.entries.single.group, 'Malaysia');
    });

    test('plain text: URL per line and "name,url" / "name | url"', () {
      final r = PlaylistParser.parse('# my list\nhttps://t.example.com/live/one.m3u8\n'
          'Two, https://t.example.com/two.m3u8\nThree | http://t.example.com/3/index.m3u8\n');
      expect(r.format, PlaylistFormat.text);
      expect(r.entries.map((e) => e.name), ['one', 'Two', 'Three']);
    });

    test('unknown content', () {
      expect(PlaylistParser.parse('hello world').format, PlaylistFormat.unknown);
    });
  });

  group('PlaylistStore', () {
    test('add from text, edit, delete entries and playlists, persists', () async {
      final cache = MemoryCacheStore();
      final store = PlaylistStore(cache: cache, client: MockClient((_) async => http.Response('', 404)));
      final r = await store.add(name: 'Mine', text: m3u);
      expect(r.ok, isTrue);
      final id = r.playlist!.id;
      expect(await store.addEntry(id, PlaylistEntry(name: 'New', url: 'http://n.example.com/n.m3u8')), isNull);
      expect(await store.addEntry(id, PlaylistEntry(name: 'Bad', url: 'not a url')), 'malformed');
      expect(await store.updateEntry(id, 0, PlaylistEntry(name: 'Alpha 2', url: 'https://s.example.com/a2.m3u8')), isNull);
      await store.removeEntry(id, 1);
      await store.rename(id, 'Renamed');

      final again = PlaylistStore(cache: cache, client: MockClient((_) async => http.Response('', 404)));
      await again.load();
      final pl = again.byId(id)!;
      expect(pl.name, 'Renamed');
      expect(pl.entries.map((e) => e.name), ['Alpha 2', 'Charlie', 'New']);
      expect(pl.entries[1].headers['User-Agent'], 'UA2');

      await again.remove(id);
      expect(again.playlists, isEmpty);
    });

    test('add from URL and refresh; failed refresh keeps entries', () async {
      var body = '#EXTM3U\n#EXTINF:-1,One\nhttps://u.example.com/1.m3u8\n';
      var fail = false;
      final store = PlaylistStore(
          cache: MemoryCacheStore(),
          client: MockClient((_) async => fail ? http.Response('x', 500) : http.Response(body, 200)));
      final r = await store.add(name: '', url: 'http://lists.example.com/my.m3u');
      expect(r.ok, isTrue);
      expect(r.playlist!.name, 'lists.example.com');
      body = '$body#EXTINF:-1,Two\nhttps://u.example.com/2.m3u8\n';
      expect((await store.refresh(r.playlist!.id)).playlist!.entries.length, 2);
      fail = true;
      final f = await store.refresh(r.playlist!.id);
      expect(f.ok, isFalse);
      expect(store.byId(r.playlist!.id)!.entries.length, 2);
    });

    test('channels: stable ids, stream type, headers reach the player source', () {
      final pl = UserPlaylist(id: 'p1', name: 'P', entries: [
        PlaylistEntry(name: 'A', url: 'https://a.example.com/x.mpd', headers: {'Referer': 'https://r/'}),
        PlaylistEntry(name: 'B', url: 'http://b.example.com/y.m3u8'),
      ]);
      final ch = pl.toChannels();
      expect(ch[0].streamType, StreamType.dash);
      expect(ch[1].streamType, StreamType.hls);
      expect(UserPlaylist.playlistIdOf(ch[0].id), 'p1');
      expect(ch[0].id, UserPlaylist.channelId('p1', 'https://a.example.com/x.mpd'));
      final src = buildSources(ch[1], UrlPolicy.userContent());
      expect(src.single.url, 'http://b.example.com/y.m3u8');
      expect(buildSources(ch[0], UrlPolicy.userContent()).single.headers, {'Referer': 'https://r/'});
      // The database policy still rejects arbitrary/cleartext hosts.
      expect(buildSources(ch[1], UrlPolicy(streamDomains: ['a.example.com'], officialDomains: [])), isEmpty);
    });
  });
}
