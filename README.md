# KomandoPisu v1.0.0

Aplikasi perintah suara premium: kamu bosnya, Gemini API mandornya,
akun-akun Muse pekerjanya.

- Package `com.mrunited.komandopisu`, install berdampingan dengan
  Musepisu/Musepisu 2/Musepisu45/Musepisu55.
- Import/export backup yang sama persis (`musepisu-sync-encrypted`)
  dari semua versi Pisu. Akun 1-9, nama, peran, akun utama ikut.
  Login segar tidak ditimpa backup lama.
- Tekan tombol mikrofon besar, ngomong perintah singkat bahasa
  Indonesia, tekan lagi berhenti. Gemini membagi tugas ke akun
  sesuai peran, akun bekerja antre satu-satu, hasil jadi kartu,
  Gemini membacakan ringkasannya. Bilang "bacakan lagi", "stop",
  "pelan-pelan", atau "menurutmu..." untuk pendapat Gemini.
- Mode headset/background di Pengaturan Gemini: notifikasi tetap +
  tombol headset toggle mikrofon + widget satu tombol. Mikrofon
  hanya menyala sesudah tombol ditekan, tidak pernah dengar sendiri.
- Saklar Kunci Luar Negeri dan Papan Komando dari Musepisu55 tetap ada.
- Tema gelap navy-emas bawaan, pastel terang pilihan di pengaturan.

## Kunci API Gemini (wajib, gratis)

1. Buka Google AI Studio, buat API key gratis.
2. Jangan aktifkan billing kalau mau tetap gratis; kuota habis =
   berhenti (429), tidak menagih.
3. Di paket gratis, isi percakapan bisa dipakai Google memperbaiki
   produk. Jangan kirim data rahasia lewat Gemini gratis.
4. Di KomandoPisu: tombol Gemini -> tempel kunci -> Simpan & Tes.
   Kunci tersimpan terenkripsi Android Keystore di HP ini saja,
   tidak ikut backup, jangan kirim kunci ke chat.

Tanpa API key pun langsung bisa dipakai: akun Muse utama jadi mandor. Gemini Helium lewat Interactions API hanya pilihan tambahan bila kunci API dimasukkan dan tesnya berhasil, bisa diganti di pengaturan bila
Google mengubah nama/kuota model gratis.

## Batas jujur

- Otomasi akun Muse memakai DOM WebView generik (heuristik);
  tampilan Muse berubah bisa membuat kirim/ekstrak jawaban gagal,
  dan kegagalan dilaporkan per akun.
- Di HP tugas antre satu-satu karena cookie WebView global.
- Pengenalan suara memakai layanan suara Android HP (id-ID);
  kualitas tergantung HP dan sinyal.
- Tombol headset tergantung headset/Android; cadangan widget dan
  notifikasi.


