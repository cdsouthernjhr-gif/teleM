# Playlist Saya

Dengan Playlist Saya, anda boleh menambah senarai saluran sendiri. Playlist ini **disimpan dalam peranti sahaja**; ia tidak dimuat naik ke mana-mana dan tidak bercampur dengan pangkalan data GitHub.

## Cara guna

1. Di skrin utama, pilih tab **▶ Playlist Saya**.
2. Tekan **TAMBAH PLAYLIST**. Masukkan nama dan sama ada:
   - **URL** playlist (`http://` atau `https://`), atau
   - **tampal** kandungan playlist terus ke dalam kotak teks.
3. Untuk setiap playlist yang disenaraikan:
   - **BUKA**: senarai saluran, dengan penapis mengikut kumpulan (`group-title`).
   - **MUAT SEMULA**: ambil semula dari URL. Senarai lama digantikan; jika gagal, senarai lama dikekalkan.
   - **EDIT**: tukar nama atau URL.
   - **PADAM**: buang playlist.
4. Dalam skrin playlist:
   - **TAMBAH SALURAN**: tambah saluran secara manual. Medan yang ada ialah nama, URL, kumpulan, Referer dan User-Agent.
   - **EDIT** / **PADAM**: ubah atau buang satu saluran.
   - **UJI SEMUA**: semak status setiap stream (ONLINE, OFFLINE dan lain-lain).

## Format yang disokong

| Format | Contoh |
|---|---|
| M3U / M3U8 | `#EXTM3U` → `#EXTINF:-1 tvg-logo="…" group-title="Berita",Nama` → URL |
| PLS | `[playlist]`, `File1=…`, `Title1=…` |
| XSPF | `<playlist><trackList><track><title>…</title><location>…</location></track>` |
| JSON | `[{"name":"…","url":"…","group":"…","referer":"…"}]`, `{"channels":[…]}`, atau format `channels.json` aplikasi ini |
| Teks | satu URL setiap baris, atau `Nama, URL` / `Nama \| URL` |

Header setiap saluran dibaca dan dihantar semasa main:
- `#EXTVLCOPT:http-referrer=` / `http-user-agent=` / `http-origin=`
- `#EXTHTTP:{"Referer":"…"}`
- akhiran gaya Kodi `URL|Referer=…&User-Agent=…`

Jenis stream dikesan daripada URL: `.mpd` = DASH, `.mp4` = MP4, selain itu HLS.

## Had

- Saluran yang memerlukan **kunci DRM** (`#KODIPROP … license_key`, ClearKey, Widevine) **tidak disokong** dan dilangkau. Bilangannya dipaparkan selepas import.
- Saiz maksimum: 3 MB dan 5000 saluran setiap playlist.
- Logo daripada playlist tidak dimuat turun; aplikasi memaparkan monogram.
- Pangkalan data rasmi (tab negara) kekal dengan polisi HTTPS dan senarai domain yang disahkan.
