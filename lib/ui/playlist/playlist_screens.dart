// "Playlist Saya": the user's own playlists (personal use, stored on device).

import 'package:flutter/material.dart';

import '../../core/strings.dart';
import '../../data/models.dart';
import '../../data/playlist_parser.dart';
import '../../data/playlist_store.dart';
import '../home/home_screen.dart';
import '../widgets/common.dart';

Widget _button(String label, VoidCallback? onTap,
        {Key? key, bool autofocus = false, IconData? icon, Color color = AppColors.surfaceHi}) =>
    FocusTile(
      key: key,
      autofocus: autofocus,
      color: color,
      radius: 8,
      padding: const EdgeInsets.symmetric(horizontal: 12, vertical: 8),
      onTap: onTap,
      child: Row(mainAxisSize: MainAxisSize.min, children: [
        if (icon != null) ...[Icon(icon, size: 16, color: AppColors.text), const SizedBox(width: 6)],
        Text(label, style: const TextStyle(color: AppColors.text, fontSize: 12, fontWeight: FontWeight.w700)),
      ]),
    );

Future<bool> _confirm(BuildContext context, S s) async =>
    await showDialog<bool>(
      context: context,
      builder: (_) => AlertDialog(
        backgroundColor: AppColors.surface,
        title: Text(s.t('confirm_delete'), style: const TextStyle(color: AppColors.text)),
        actions: [
          TextButton(onPressed: () => Navigator.pop(context, false), child: Text(s.t('cancel'))),
          TextButton(
              key: const ValueKey('btn_confirm_delete'),
              autofocus: true,
              onPressed: () => Navigator.pop(context, true),
              child: Text(s.t('delete'), style: const TextStyle(color: Color(0xFFE74C3C)))),
        ],
      ),
    ) ??
    false;

String _importSummary(S s, PlaylistImportResult r) {
  if (!r.ok) return '${s.t('import_failed')}: ${r.error}';
  final p = r.parse;
  final parts = ['${s.t('imported')} ${p.entries.length} ${s.t('entries')} (${p.format.name.toUpperCase()})'];
  if (p.skippedDrm > 0) parts.add('${p.skippedDrm} ${s.t('skipped_drm')}');
  final other = p.skippedInvalid + p.skippedDuplicate;
  if (other > 0) parts.add('$other ${s.t('skipped_other')}');
  return parts.join(' · ');
}

/// Shown inside the home screen when the "Playlist Saya" tab is selected.
class PlaylistHome extends StatelessWidget {
  const PlaylistHome({super.key});

  @override
  Widget build(BuildContext context) {
    final app = AppScope.of(context);
    final s = app.s;
    final lists = app.playlists.playlists;
    return ListView(
      padding: const EdgeInsets.only(top: 8, bottom: 24),
      children: [
        Wrap(spacing: 10, runSpacing: 8, crossAxisAlignment: WrapCrossAlignment.center, children: [
          _button(s.t('add_playlist'), () => _showAddPlaylist(context),
              key: const ValueKey('btn_add_playlist'), icon: Icons.playlist_add, color: AppColors.accent.withValues(alpha: 0.25)),
          Text(s.t('playlist_formats'), style: const TextStyle(color: AppColors.textDim, fontSize: 11)),
        ]),
        const SizedBox(height: 12),
        if (lists.isEmpty)
          Padding(
            padding: const EdgeInsets.only(top: 30),
            child: Center(child: Text(s.t('no_playlists'), style: const TextStyle(color: AppColors.textDim))),
          ),
        for (final p in lists) _PlaylistCard(playlist: p),
      ],
    );
  }
}

class _PlaylistCard extends StatelessWidget {
  const _PlaylistCard({required this.playlist});
  final UserPlaylist playlist;

  @override
  Widget build(BuildContext context) {
    final app = AppScope.of(context);
    final s = app.s;
    final p = playlist;
    return Container(
      key: ValueKey('playlist_${p.id}'),
      margin: const EdgeInsets.only(bottom: 10),
      padding: const EdgeInsets.all(12),
      decoration: BoxDecoration(color: AppColors.surface, borderRadius: BorderRadius.circular(10)),
      child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
        Row(children: [
          const Icon(Icons.queue_music, color: AppColors.accent),
          const SizedBox(width: 8),
          Expanded(
            child: Text(p.name,
                overflow: TextOverflow.ellipsis,
                style: const TextStyle(color: AppColors.text, fontSize: 16, fontWeight: FontWeight.w800)),
          ),
          Text('${p.entries.length} ${s.t('entries')} · ${p.format.toUpperCase()}',
              style: const TextStyle(color: AppColors.textDim, fontSize: 12)),
        ]),
        if (p.isRemote)
          Padding(
            padding: const EdgeInsets.only(top: 4),
            child: Text(p.sourceUrl,
                maxLines: 1, overflow: TextOverflow.ellipsis, style: const TextStyle(color: AppColors.textDim, fontSize: 11)),
          ),
        const SizedBox(height: 8),
        Wrap(spacing: 8, runSpacing: 8, children: [
          _button(s.t('open'), () => Navigator.of(context).push(MaterialPageRoute<void>(
              builder: (_) => PlaylistScreen(playlistId: p.id))), key: ValueKey('open_${p.id}'), icon: Icons.play_arrow),
          if (p.isRemote)
            _button(s.t('refresh'), () async {
              final r = await app.refreshPlaylist(p.id);
              if (context.mounted) showSnack(context, _importSummary(s, r));
            }, icon: Icons.refresh),
          _button(s.t('edit'), () => _showEditPlaylist(context, p), key: ValueKey('edit_${p.id}'), icon: Icons.edit),
          _button(s.t('delete'), () async {
            if (await _confirm(context, s)) await app.deletePlaylist(p.id);
          }, key: ValueKey('delete_${p.id}'), icon: Icons.delete_outline),
        ]),
      ]),
    );
  }
}

InputDecoration _dec(String label) => InputDecoration(
      labelText: label,
      labelStyle: const TextStyle(color: AppColors.textDim),
      enabledBorder: const OutlineInputBorder(borderSide: BorderSide(color: AppColors.surfaceHi)),
      focusedBorder: const OutlineInputBorder(borderSide: BorderSide(color: AppColors.accent, width: 2)),
      isDense: true,
    );

Future<void> _showAddPlaylist(BuildContext context) async {
  final app = AppScope.read(context);
  final s = app.s;
  final name = TextEditingController();
  final url = TextEditingController();
  final text = TextEditingController();
  var busy = false;
  await showDialog<void>(
    context: context,
    builder: (ctx) => StatefulBuilder(
      builder: (ctx, setState) => AlertDialog(
        backgroundColor: AppColors.surface,
        title: Text(s.t('add_playlist'), style: const TextStyle(color: AppColors.text)),
        content: SizedBox(
          width: 560,
          child: SingleChildScrollView(
            child: Column(mainAxisSize: MainAxisSize.min, children: [
              TextField(key: const ValueKey('f_pl_name'), controller: name, autofocus: true, decoration: _dec(s.t('playlist_name')),
                  style: const TextStyle(color: AppColors.text)),
              const SizedBox(height: 10),
              TextField(
                  key: const ValueKey('f_pl_url'),
                  controller: url,
                  keyboardType: TextInputType.url,
                  decoration: _dec(s.t('playlist_url')),
                  style: const TextStyle(color: AppColors.text)),
              const SizedBox(height: 10),
              TextField(
                  key: const ValueKey('f_pl_text'),
                  controller: text,
                  minLines: 3,
                  maxLines: 6,
                  decoration: _dec(s.t('playlist_paste')),
                  style: const TextStyle(color: AppColors.text, fontSize: 12, fontFamily: 'monospace')),
              const SizedBox(height: 8),
              Text('${s.t('playlist_formats')}\n${s.t('playlist_drm_note')}',
                  style: const TextStyle(color: AppColors.textDim, fontSize: 11)),
            ]),
          ),
        ),
        actions: [
          TextButton(onPressed: busy ? null : () => Navigator.pop(ctx), child: Text(s.t('cancel'))),
          TextButton(
            key: const ValueKey('btn_save_playlist'),
            onPressed: busy
                ? null
                : () async {
                    if (url.text.trim().isEmpty && text.text.trim().isEmpty) {
                      showSnack(context, s.t('need_url_or_text'));
                      return;
                    }
                    setState(() => busy = true);
                    final r = await app.addPlaylist(name: name.text, url: url.text, text: text.text);
                    if (!ctx.mounted) return;
                    setState(() => busy = false);
                    showSnack(context, _importSummary(s, r));
                    if (r.ok) Navigator.pop(ctx);
                  },
            child: busy
                ? const SizedBox(width: 16, height: 16, child: CircularProgressIndicator(strokeWidth: 2))
                : Text(s.t('save')),
          ),
        ],
      ),
    ),
  );
}

Future<void> _showEditPlaylist(BuildContext context, UserPlaylist p) async {
  final app = AppScope.read(context);
  final s = app.s;
  final name = TextEditingController(text: p.name);
  final url = TextEditingController(text: p.sourceUrl);
  await showDialog<void>(
    context: context,
    builder: (ctx) => AlertDialog(
      backgroundColor: AppColors.surface,
      title: Text(s.t('edit_playlist'), style: const TextStyle(color: AppColors.text)),
      content: SizedBox(
        width: 520,
        child: Column(mainAxisSize: MainAxisSize.min, children: [
          TextField(controller: name, autofocus: true, decoration: _dec(s.t('playlist_name')),
              style: const TextStyle(color: AppColors.text)),
          const SizedBox(height: 10),
          TextField(controller: url, decoration: _dec(s.t('playlist_url')), style: const TextStyle(color: AppColors.text)),
          const SizedBox(height: 6),
          Text(s.t('refresh_overwrites'), style: const TextStyle(color: AppColors.textDim, fontSize: 11)),
        ]),
      ),
      actions: [
        TextButton(onPressed: () => Navigator.pop(ctx), child: Text(s.t('cancel'))),
        TextButton(
          onPressed: () async {
            final u = url.text.trim();
            if (u.isNotEmpty && PlaylistStore.entryProblem(u) != null) {
              showSnack(context, s.t('invalid_url'));
              return;
            }
            await app.editPlaylist(p.id, name.text, sourceUrl: u);
            if (ctx.mounted) Navigator.pop(ctx);
          },
          child: Text(s.t('save')),
        ),
      ],
    ),
  );
}

/// Add (index == null) or edit one entry.
Future<void> showEntryDialog(BuildContext context, String playlistId, {int? index}) async {
  final app = AppScope.read(context);
  final s = app.s;
  final pl = app.playlists.byId(playlistId);
  if (pl == null) return;
  final e = index == null ? null : pl.entries[index];
  final name = TextEditingController(text: e?.name ?? '');
  final url = TextEditingController(text: e?.url ?? '');
  final group = TextEditingController(text: e?.group ?? '');
  final referer = TextEditingController(text: e?.headers['Referer'] ?? '');
  final ua = TextEditingController(text: e?.headers['User-Agent'] ?? '');
  await showDialog<void>(
    context: context,
    builder: (ctx) => AlertDialog(
      backgroundColor: AppColors.surface,
      title: Text(index == null ? s.t('add_channel') : s.t('edit_channel'), style: const TextStyle(color: AppColors.text)),
      content: SizedBox(
        width: 560,
        child: SingleChildScrollView(
          child: Column(mainAxisSize: MainAxisSize.min, children: [
            TextField(key: const ValueKey('f_ch_name'), controller: name, autofocus: true,
                decoration: _dec(s.t('channel_name')), style: const TextStyle(color: AppColors.text)),
            const SizedBox(height: 10),
            TextField(key: const ValueKey('f_ch_url'), controller: url, keyboardType: TextInputType.url,
                decoration: _dec(s.t('channel_url')), style: const TextStyle(color: AppColors.text)),
            const SizedBox(height: 10),
            TextField(controller: group, decoration: _dec(s.t('channel_group')), style: const TextStyle(color: AppColors.text)),
            const SizedBox(height: 10),
            TextField(controller: referer, decoration: _dec(s.t('header_referer')), style: const TextStyle(color: AppColors.text)),
            const SizedBox(height: 10),
            TextField(controller: ua, decoration: _dec(s.t('header_ua')), style: const TextStyle(color: AppColors.text)),
          ]),
        ),
      ),
      actions: [
        TextButton(onPressed: () => Navigator.pop(ctx), child: Text(s.t('cancel'))),
        TextButton(
          key: const ValueKey('btn_save_entry'),
          onPressed: () async {
            final headers = <String, String>{
              if (referer.text.trim().isNotEmpty) 'Referer': referer.text.trim(),
              if (ua.text.trim().isNotEmpty) 'User-Agent': ua.text.trim(),
            };
            final entry = PlaylistEntry(name: name.text, url: url.text, group: group.text.trim(), headers: headers);
            final err = index == null
                ? await app.addPlaylistEntry(playlistId, entry)
                : await app.editPlaylistEntry(playlistId, index, entry);
            if (err != null) {
              if (context.mounted) showSnack(context, '${s.t('invalid_url')} ($err)');
              return;
            }
            if (ctx.mounted) Navigator.pop(ctx);
          },
          child: Text(s.t('save')),
        ),
      ],
    ),
  );
}

/// Channels of one playlist, with group filter, play, add/edit/delete.
class PlaylistScreen extends StatefulWidget {
  const PlaylistScreen({super.key, required this.playlistId});
  final String playlistId;

  @override
  State<PlaylistScreen> createState() => _PlaylistScreenState();
}

class _PlaylistScreenState extends State<PlaylistScreen> {
  String _group = '';

  @override
  Widget build(BuildContext context) {
    final app = AppScope.of(context);
    final s = app.s;
    final pl = app.playlists.byId(widget.playlistId);
    if (pl == null) {
      return Scaffold(backgroundColor: AppColors.bg, appBar: AppBar(backgroundColor: AppColors.bg));
    }
    final channels = pl.toChannels();
    final groups = <String>{for (final e in pl.entries) e.group}.where((g) => g.isNotEmpty).toList()..sort();
    final items = <(int, Channel)>[
      for (var i = 0; i < channels.length; i++)
        if (_group.isEmpty || pl.entries[i].group == _group) (i, channels[i]),
    ];
    return Scaffold(
      backgroundColor: AppColors.bg,
      appBar: AppBar(
        backgroundColor: AppColors.bg,
        foregroundColor: AppColors.text,
        title: Text('${pl.name} (${pl.entries.length})'),
      ),
      body: FocusTraversalGroup(
        child: Padding(
          padding: const EdgeInsets.fromLTRB(20, 4, 20, 0),
          child: Column(crossAxisAlignment: CrossAxisAlignment.stretch, children: [
            Wrap(spacing: 8, runSpacing: 8, children: [
              _button(s.t('add_channel'), () => showEntryDialog(context, pl.id),
                  key: const ValueKey('btn_add_entry'), icon: Icons.add, autofocus: channels.isEmpty),
              _button(app.healthRunning ? '${s.t('health_running')} ${app.healthDone}/${app.healthTotal}' : s.t('test_all'),
                  app.healthRunning ? null : () => app.runPlaylistHealthCheck(pl.id),
                  icon: Icons.health_and_safety_outlined),
            ]),
            if (groups.isNotEmpty) ...[
              const SizedBox(height: 8),
              SizedBox(
                height: 38,
                child: ListView(scrollDirection: Axis.horizontal, children: [
                  for (final g in ['', ...groups])
                    Padding(
                      padding: const EdgeInsets.only(right: 8),
                      child: FocusTile(
                        selected: _group == g,
                        radius: 19,
                        padding: const EdgeInsets.symmetric(horizontal: 14, vertical: 8),
                        onTap: () => setState(() => _group = g),
                        child: Text(g.isEmpty ? s.t('all_groups') : g,
                            style: TextStyle(color: _group == g ? AppColors.accent : AppColors.textDim, fontSize: 13)),
                      ),
                    ),
                ]),
              ),
            ],
            const SizedBox(height: 8),
            Expanded(
              child: ListView.separated(
                padding: const EdgeInsets.only(bottom: 24),
                itemCount: items.length,
                separatorBuilder: (_, __) => const SizedBox(height: 6),
                itemBuilder: (_, k) {
                  final (i, c) = items[k];
                  final e = pl.entries[i];
                  return Row(children: [
                    Expanded(
                      child: FocusTile(
                        key: ValueKey('entry_$i'),
                        autofocus: k == 0 && channels.isNotEmpty,
                        padding: const EdgeInsets.all(8),
                        onTap: () => HomeScreen.openPlayer(context, c),
                        child: Row(children: [
                          ChannelLogo(c, size: 36),
                          const SizedBox(width: 10),
                          Expanded(
                            child: Column(crossAxisAlignment: CrossAxisAlignment.start, children: [
                              Text(c.name,
                                  overflow: TextOverflow.ellipsis,
                                  style: const TextStyle(color: AppColors.text, fontWeight: FontWeight.w700)),
                              Text(
                                  [if (e.group.isNotEmpty) e.group, c.streamType.json.toUpperCase(),
                                    if (e.headers.isNotEmpty) 'headers'].join(' · '),
                                  style: const TextStyle(color: AppColors.textDim, fontSize: 11)),
                            ]),
                          ),
                          StatusBadge(app.statusOf(c), compact: true),
                        ]),
                      ),
                    ),
                    const SizedBox(width: 6),
                    _button(s.t('edit'), () => showEntryDialog(context, pl.id, index: i), key: ValueKey('edit_entry_$i')),
                    const SizedBox(width: 6),
                    _button(s.t('delete'), () async {
                      if (await _confirm(context, s)) await app.deletePlaylistEntry(pl.id, i);
                    }, key: ValueKey('delete_entry_$i')),
                  ]);
                },
              ),
            ),
          ]),
        ),
      ),
    );
  }
}
