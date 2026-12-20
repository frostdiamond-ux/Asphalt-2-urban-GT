#!/usr/bin/env python3
"""Prepare a J2ME-Loader checkout so `assembleMidletDebug` builds a standalone,
landscape-only APK of one MIDlet jar.

What it does
  1. Splits the game jar: classes -> app/libs/game-classes.jar,
     everything else -> app/src/midlet/resources/, manifest ->
     app/src/midlet/resources/MIDLET-META-INF/MANIFEST.MF
  2. Adds `midletImplementation files('libs/game-classes.jar')` to app/build.gradle
  3. Copies overlay/LandscapeControls.java into MicroActivity's package
  4. Patches MicroActivity.java: force landscape, attach the touch overlay,
     optionally drop the stock virtual keyboard layer.
  5. Patches Canvas.java: always use bilinear smoothing when the game screen
     is scaled up (the pixels are no longer blocky).

  6. Menulis ulang bytecode game: Class.getResourceAsStream(String) diganti
     ContextHolder.getResourceAsStream(Class, String). Game J2ME sering memakai
     "".getClass().getResourceAsStream(...); di Android String.class dimuat oleh
     class loader sistem sehingga hasilnya null dan layar game hitam. Ini yang
     juga dilakukan converter J2ME-Loader pada mode biasa.
  7. Membuang contoh bawaan flavor midlet (HelloMidlet.java, sample.ext).
  9. Suara mesin + shift: mengalihkan e.y() (frame balapan) dan d.a(II) (MIDI)
     ke SfxHook, menyalin EngineSound/SfxHook dan sfx/ ke assets flavor midlet.
  8. Layar penuh: MicroLoader dipaksa memakai skala "regangkan ke layar" (tanpa
     bar abu-abu / letterbox) dengan latar hitam, apa pun isi profil tersimpan.

Every patch fails loudly if its anchor is not found, so a changed upstream
shows up as a clear error in the Actions log instead of a silent no-op.
"""
import argparse
import os
import re
import shutil
import sys
import zipfile

MARK = "landscape-port patch"


def die(msg):
    print("ERROR: " + msg, file=sys.stderr)
    sys.exit(1)


def read(path):
    with open(path, "r", encoding="utf-8") as f:
        return f.read()


def write(path, text):
    with open(path, "w", encoding="utf-8", newline="") as f:
        f.write(text)


def safe_rel(name):
    norm = os.path.normpath(name).replace("\\", "/")
    if norm.startswith("/") or norm.startswith("../") or norm == "..":
        die("unsafe path inside jar: " + name)
    return norm


# ---------------------------------------------------------------------------
# Bytecode rewrite: Class.getResourceAsStream -> ContextHolder.getResourceAsStream
# ---------------------------------------------------------------------------
import struct

_OLD_OWNER = "java/lang/Class"
_OLD_NAME = "getResourceAsStream"
_OLD_DESC = "(Ljava/lang/String;)Ljava/io/InputStream;"
_NEW_OWNER = "javax/microedition/util/ContextHolder"
_NEW_DESC = "(Ljava/lang/Class;Ljava/lang/String;)Ljava/io/InputStream;"


def _insn_len(code, i):
    o = code[i]
    if o in (0x10, 0x12, 0xbc, 0xa9) or 0x15 <= o <= 0x19 or 0x36 <= o <= 0x3a:
        return 2
    if o in (0x11, 0x13, 0x14, 0x84, 0xbb, 0xbd, 0xc0, 0xc1, 0xc6, 0xc7) \
            or 0x99 <= o <= 0xa8 or 0xb2 <= o <= 0xb8:
        return 3
    if o in (0xb9, 0xba, 0xc8, 0xc9):
        return 5
    if o == 0xc5:
        return 4
    if o == 0xc4:
        return 6 if code[i + 1] == 0x84 else 4
    if o == 0xaa:
        j = (i + 4) & ~3
        lo, hi = struct.unpack(">ii", code[j + 4:j + 12])
        return j + 12 + 4 * (hi - lo + 1) - i
    if o == 0xab:
        j = (i + 4) & ~3
        n = struct.unpack(">i", code[j + 4:j + 8])[0]
        return j + 8 + 8 * n - i
    return 1


def rewrite_resource_calls(data):
    """Return (new_bytes, n_replaced). Class files without the call come back unchanged."""
    if data[:4] != b"\xca\xfe\xba\xbe":
        return data, 0
    n = struct.unpack(">H", data[8:10])[0]
    pos = 10
    utf = {}
    classes = {}
    nat = {}
    mrefs = {}
    k = 1
    while k < n:
        t = data[pos]
        pos += 1
        if t == 1:
            ln = struct.unpack(">H", data[pos:pos + 2])[0]
            utf[k] = data[pos + 2:pos + 2 + ln].decode("utf-8", "replace")
            pos += 2 + ln
        elif t in (3, 4):
            pos += 4
        elif t in (5, 6):
            pos += 8
            k += 1
        elif t == 7:
            classes[k] = struct.unpack(">H", data[pos:pos + 2])[0]
            pos += 2
        elif t in (8, 16):
            pos += 2
        elif t == 12:
            nat[k] = struct.unpack(">HH", data[pos:pos + 4])
            pos += 4
        elif t == 10:
            mrefs[k] = struct.unpack(">HH", data[pos:pos + 4])
            pos += 4
        elif t in (9, 11, 18):
            pos += 4
        elif t == 15:
            pos += 3
        else:
            die("constant pool tag tidak dikenal: %d" % t)
        k += 1
    pool_end = pos

    targets = set()
    for idx, (ci, ni) in mrefs.items():
        if utf.get(classes.get(ci)) != _OLD_OWNER or ni not in nat:
            continue
        a, b = nat[ni]
        if utf.get(a) == _OLD_NAME and utf.get(b) == _OLD_DESC:
            targets.add(idx)
    if not targets:
        return data, 0

    def u8(s):
        b = s.encode("utf-8")
        return b"\x01" + struct.pack(">H", len(b)) + b

    base = n
    extra = (u8(_NEW_OWNER)                                  # base
             + b"\x07" + struct.pack(">H", base)             # base+1  Class
             + u8(_OLD_NAME)                                 # base+2
             + u8(_NEW_DESC)                                 # base+3
             + b"\x0c" + struct.pack(">HH", base + 2, base + 3)   # base+4 NameAndType
             + b"\x0a" + struct.pack(">HH", base + 1, base + 4))  # base+5 Methodref
    new_ref = base + 5

    rest = bytearray(data[pool_end:])
    p = 6  # access, this, super
    ic = struct.unpack(">H", rest[p:p + 2])[0]
    p += 2 + 2 * ic

    def skip_attrs(p):
        c = struct.unpack(">H", rest[p:p + 2])[0]
        p += 2
        for _ in range(c):
            ln = struct.unpack(">I", rest[p + 2:p + 6])[0]
            p += 6 + ln
        return p

    fc = struct.unpack(">H", rest[p:p + 2])[0]
    p += 2
    for _ in range(fc):
        p = skip_attrs(p + 6)
    mc = struct.unpack(">H", rest[p:p + 2])[0]
    p += 2
    replaced = 0
    for _ in range(mc):
        p += 6
        ac = struct.unpack(">H", rest[p:p + 2])[0]
        p += 2
        for _ in range(ac):
            ni = struct.unpack(">H", rest[p:p + 2])[0]
            ln = struct.unpack(">I", rest[p + 2:p + 6])[0]
            body = p + 6
            if utf.get(ni) == "Code":
                cl = struct.unpack(">I", rest[body + 4:body + 8])[0]
                cs = body + 8
                code = bytes(rest[cs:cs + cl])
                i = 0
                while i < cl:
                    if rest[cs + i] == 0xb6 and \
                            struct.unpack(">H", rest[cs + i + 1:cs + i + 3])[0] in targets:
                        rest[cs + i] = 0xb8  # invokestatic, same length
                        rest[cs + i + 1:cs + i + 3] = struct.pack(">H", new_ref)
                        replaced += 1
                    i += _insn_len(code, i)
            p = body + ln

    head = bytearray(data[:10])
    head[8:10] = struct.pack(">H", n + 6)
    return bytes(head) + data[10:pool_end] + extra + bytes(rest), replaced


# ---------------------------------------------------------------------------
# Bytecode: alihkan satu Methodref ke method statis lain (hook suara/balapan)
# ---------------------------------------------------------------------------
_HOOK_OWNER = "javax/microedition/shell/SfxHook"


def redirect_methodrefs(data, redirects):
    """redirects: list of (owner, name, desc, new_owner, new_name).

    Mengubah Methodref yang cocok supaya menunjuk ke new_owner.new_name dengan
    descriptor yang sama. Instruksi invokestatic tidak berubah. Return
    (bytes_baru, jumlah_methodref_dialihkan).
    """
    if data[:4] != b"\xca\xfe\xba\xbe":
        return data, 0
    n = struct.unpack(">H", data[8:10])[0]
    pos = 10
    utf, classes, nat, mrefs = {}, {}, {}, {}
    k = 1
    while k < n:
        t = data[pos]
        pos += 1
        if t == 1:
            ln = struct.unpack(">H", data[pos:pos + 2])[0]
            utf[k] = data[pos + 2:pos + 2 + ln].decode("utf-8", "replace")
            pos += 2 + ln
        elif t in (3, 4):
            pos += 4
        elif t in (5, 6):
            pos += 8
            k += 1
        elif t == 7:
            classes[k] = struct.unpack(">H", data[pos:pos + 2])[0]
            pos += 2
        elif t in (8, 16):
            pos += 2
        elif t == 12:
            nat[k] = struct.unpack(">HH", data[pos:pos + 4])
            pos += 4
        elif t == 10:
            mrefs[k] = pos  # posisi isi (class_index, nat_index)
            pos += 4
        elif t in (9, 11, 18):
            pos += 4
        elif t == 15:
            pos += 3
        else:
            die("constant pool tag tidak dikenal: %d" % t)
        k += 1
    pool_end = pos

    buf = bytearray(data)
    extra = bytearray()
    nxt = n
    done = 0

    def u8(s):
        b = s.encode("utf-8")
        return b"\x01" + struct.pack(">H", len(b)) + b

    for owner, name, desc, new_owner, new_name in redirects:
        hits = []
        for idx, p in mrefs.items():
            ci, ni = struct.unpack(">HH", data[p:p + 4])
            if utf.get(classes.get(ci)) != owner or ni not in nat:
                continue
            a, b = nat[ni]
            if utf.get(a) == name and utf.get(b) == desc:
                hits.append(p)
        if not hits:
            continue
        # entri baru: Utf8 owner, Class, Utf8 name, Utf8 desc, NameAndType
        desc_idx = next(i for i, v in utf.items() if v == desc)
        o_utf, o_cls, n_utf, nt = nxt, nxt + 1, nxt + 2, nxt + 3
        extra += u8(new_owner)
        extra += b"\x07" + struct.pack(">H", o_utf)
        extra += u8(new_name)
        extra += b"\x0c" + struct.pack(">HH", n_utf, desc_idx)
        nxt += 4
        for p in hits:
            buf[p:p + 4] = struct.pack(">HH", o_cls, nt)
            done += 1
    if not done:
        return data, 0
    buf[8:10] = struct.pack(">H", nxt)
    return bytes(buf[:pool_end]) + bytes(extra) + bytes(buf[pool_end:]), done


# ---------------------------------------------------------------------------
# Menu suara: hapus pertanyaan "DO YOU WANT SOUND?" di awal; jadikan baris SOUND
# di Options (menu utama) dan menu jeda sebagai pilihan 4 tingkat; teks About.
#
#   e.jI (flag suara milik game, disimpan di RMS "Asphalt2")  ->  0..3
#     0 = OFF   1 = MUSIC   2 = MUSIC+SFX   3 = ALL+CAR (musik + sfx + suara mesin)
#
# Semua perubahan bytecode berukuran sama (tanpa menggeser offset) dan diperiksa
# terhadap byte aslinya; kalau jar-nya berbeda, build berhenti dengan pesan jelas.
# Label tampil dari TEXT.pak (diubah di bawah) -- sesuaikan di sini bila terlalu panjang.
# ---------------------------------------------------------------------------
SOUND_LABELS_MAIN = ["OFF", "MUSIC", "MUSIC+SFX", "ALL+CAR"]            # Options utama
SOUND_LABELS_PAUSE = ["<OFF>", "<MUSIC>", "<MUSIC+SFX>", "<ALL+CAR>"]   # menu jeda
SOUND_DEFAULT = 2   # nilai awal bila belum ada pengaturan tersimpan (MUSIC+SFX)
# 4 slot terakhir About (sebelumnya baris kosong); huruf besar saja (font game tanpa huruf kecil)
ABOUT_LINES = [
    "\n",
    " --ANDROID PORT-- ",
    "PORT ANDROID BY : FIQ STUDIO",
    "IG : @FIQQ_GOD",
]


def _class_info(data):
    """Return (utf, fieldrefs, methods). methods: list of (name, desc, code_abs_start, code_len)."""
    n = struct.unpack(">H", data[8:10])[0]
    pos = 10
    utf, classes, nat, frefs = {}, {}, {}, {}
    k = 1
    while k < n:
        t = data[pos]
        pos += 1
        if t == 1:
            ln = struct.unpack(">H", data[pos:pos + 2])[0]
            utf[k] = data[pos + 2:pos + 2 + ln].decode("utf-8", "replace")
            pos += 2 + ln
        elif t in (3, 4):
            pos += 4
        elif t in (5, 6):
            pos += 8
            k += 1
        elif t == 7:
            classes[k] = struct.unpack(">H", data[pos:pos + 2])[0]
            pos += 2
        elif t in (8, 16):
            pos += 2
        elif t == 12:
            nat[k] = struct.unpack(">HH", data[pos:pos + 4])
            pos += 4
        elif t == 9:
            frefs[k] = struct.unpack(">HH", data[pos:pos + 4])
            pos += 4
        elif t in (10, 11, 18):
            pos += 4
        elif t == 15:
            pos += 3
        else:
            die("constant pool tag tidak dikenal: %d" % t)
        k += 1
    fieldrefs = {}
    for idx, (ci, ni) in frefs.items():
        if ni in nat:
            fieldrefs[idx] = (utf.get(classes.get(ci)), utf.get(nat[ni][0]), utf.get(nat[ni][1]))
    p = pos + 6
    p += 2 + 2 * struct.unpack(">H", data[p:p + 2])[0]

    def skip_attrs(p):
        c = struct.unpack(">H", data[p:p + 2])[0]
        p += 2
        for _ in range(c):
            p += 6 + struct.unpack(">I", data[p + 2:p + 6])[0]
        return p

    fc = struct.unpack(">H", data[p:p + 2])[0]
    p += 2
    for _ in range(fc):
        p = skip_attrs(p + 6)
    mc = struct.unpack(">H", data[p:p + 2])[0]
    p += 2
    methods = []
    for _ in range(mc):
        _acc, ni, di = struct.unpack(">HHH", data[p:p + 6])
        p += 6
        ac = struct.unpack(">H", data[p:p + 2])[0]
        p += 2
        for _ in range(ac):
            an = struct.unpack(">H", data[p:p + 2])[0]
            ln = struct.unpack(">I", data[p + 2:p + 6])[0]
            if utf.get(an) == "Code":
                cl = struct.unpack(">I", data[p + 6 + 4:p + 6 + 8])[0]
                methods.append((utf.get(ni), utf.get(di), p + 6 + 8, cl))
            p += 6 + ln
    return utf, fieldrefs, methods


def patch_sound_menu(data):
    utf, fieldrefs, methods = _class_info(data)
    b = bytearray(data)

    def code_of(name, desc):
        for m in methods:
            if m[0] == name and m[1] == desc:
                return m[2], m[3]
        die("method %s%s tidak ada di e.class" % (name, desc))

    zs, zl = code_of("z", "()V")

    def edit(off, old, new, what):
        if off + len(old) > zl or bytes(b[zs + off:zs + off + len(old)]) != old:
            die("e.z()+%d tidak cocok untuk '%s' (jar berbeda dari yang diharapkan)" % (off, what))
        b[zs + off:zs + off + len(new)] = new

    # 1) lewati layar "DO YOU WANT SOUND?": goto 987 -> goto 1237 (lompat ke setelah jI diisi)
    edit(932, bytes([0xa7, 0x00, 0x37]), bytes([0xa7, 0x01, 0x31]), "lewati pertanyaan suara")
    # 2) Options utama, baris SOUND: gambar nilai dari teks 19..22 (indeks 5..8 / sorot 16..19)
    edit(9711, bytes([0x10, 0x0e]), bytes([0x10, 0x10]), "gambar sorot SOUND")
    edit(9716, bytes([0x06]), bytes([0x08]), "gambar biasa SOUND")
    # 3) putaran nilai 0..3 (kiri dari 0 -> 3, kanan dari 3 -> 0) di Options utama
    edit(10095, bytes([0x04]), bytes([0x06]), "kiri Options")
    edit(10113, bytes([0x04]), bytes([0x06]), "kanan Options")
    # 4) menu jeda: teks nilai SOUND dari string 83.. (ditambahkan di TEXT.pak grup 2)
    edit(23269, bytes([0x10, 0x0b]), bytes([0x10, 0x53]), "teks SOUND menu jeda")
    edit(23519, bytes([0x04]), bytes([0x06]), "kiri menu jeda")
    edit(23537, bytes([0x04]), bytes([0x06]), "kanan menu jeda")

    # 5) nilai awal jI di konstruktor: iconst_1; putstatic e.jI -> iconst_<SOUND_DEFAULT>
    jref = [i for i, f in fieldrefs.items() if f == ("e", "j", "I")]   # nama field "j" bertipe int (ada juga "j" bertipe boolean)
    if len(jref) != 1:
        die("field e.j:I (flag suara) tidak ditemukan")
    ins, il = code_of("<init>", "()V")
    pat = bytes([0x04, 0xb3]) + struct.pack(">H", jref[0])
    code = bytes(b[ins:ins + il])
    if code.count(pat) != 1:
        die("pola 'iconst_1; putstatic e.jI' di konstruktor tidak unik (%d)" % code.count(pat))
    b[ins + code.index(pat)] = 0x03 + SOUND_DEFAULT   # iconst_0..iconst_5
    return bytes(b)


def patch_item_pickup(data):
    """a.a(La;I)Z: item nitro (kasus 0) dan bintang (kasus 3) tidak pernah dihapus dari
    tabel objek jalan (e.c[S] = -4096) seperti item lain, sehingga tampilannya menempel.
    Arahkan keduanya ke urutan penghapusan yang sudah ada di akhir method (offset 405)."""
    utf, fieldrefs, methods = _class_info(data)
    cand = [m for m in methods if m[0] == "a" and m[1] == "(La;I)Z"]
    if len(cand) != 1:
        die("a.a(La;I)Z tidak ditemukan")
    start, ln = cand[0][2], cand[0][3]
    b = bytearray(data)

    def edit(off, old, new, what):
        if off + 3 > ln or bytes(b[start + off:start + off + 3]) != old:
            die("a.a(La;I)Z+%d tidak cocok untuk '%s' (jar berbeda dari yang diharapkan)" % (off, what))
        b[start + off:start + off + 3] = new

    # kasus 0 (nitro): if_icmpge 416 -> 405 dan goto 416 -> 405
    edit(345, bytes([0xa2, 0x00, 0x47]), bytes([0xa2, 0x00, 0x3c]), "nitro penuh")
    edit(356, bytes([0xa7, 0x00, 0x3c]), bytes([0xa7, 0x00, 0x31]), "nitro bertambah")
    # kasus 3 (bintang): goto 416 -> 405
    edit(389, bytes([0xa7, 0x00, 0x1b]), bytes([0xa7, 0x00, 0x10]), "bintang")
    return bytes(b)


def patch_text_pak(data):
    nl = struct.unpack("<H", data[0:2])[0]
    if nl != 4:
        die("format TEXT.pak tidak dikenal (jumlah blok %d)" % nl)
    offs = [struct.unpack("<I", data[2 + 4 * i:6 + 4 * i])[0] for i in range(nl)]
    base = 2 + 4 * nl
    groups, pos = [], base
    for g in range(3):
        p = base + offs[g]
        cnt = struct.unpack("<H", data[p:p + 2])[0]
        p += 2
        items = []
        for _ in range(cnt):
            ln = struct.unpack("<H", data[p:p + 2])[0]
            items.append(data[p + 2:p + 2 + ln])
            p += 2 + ln
        groups.append(items)
        pos = p
    tail = data[pos:]
    if pos != base + offs[3]:
        die("TEXT.pak: akhir blok 2 tidak sesuai tabel offset")
    g0, g1, g2 = groups
    if len(g0) != 194 or g0[15] != b"SOUND:" or g0[20] != b"LOW" or g0[22] != b"LOUD":
        die("TEXT.pak grup 0 berbeda dari yang diharapkan")
    if len(g1) != 97 or g1[96] != b"BACK" or g1[92:96] != [b"\n"] * 4:
        die("TEXT.pak grup 1 (About) berbeda dari yang diharapkan")
    if len(g2) != 83 or g2[3] != b"SOUND:" or g2[11] != b"< OFF >":
        die("TEXT.pak grup 2 (menu jeda) berbeda dari yang diharapkan")
    for i, lab in enumerate(SOUND_LABELS_MAIN):          # teks 19..22 -> gambar nilai SOUND
        g0[19 + i] = lab.encode("latin1")
    for i, ln in enumerate(ABOUT_LINES):                # 4 slot terakhir About
        g1[92 + i] = ln.encode("latin1")
    g2.extend(lab.encode("latin1") for lab in SOUND_LABELS_PAUSE)   # indeks 83..86

    def pack(items):
        return struct.pack("<H", len(items)) + b"".join(struct.pack("<H", len(x)) + x for x in items)

    blobs = [pack(g0), pack(g1), pack(g2)]
    offsets = [0, len(blobs[0]), len(blobs[0]) + len(blobs[1]),
               len(blobs[0]) + len(blobs[1]) + len(blobs[2])]
    head = struct.pack("<H", 4) + b"".join(struct.pack("<I", o) for o in offsets)
    return head + b"".join(blobs) + tail


def split_jar(j2me, jar, engine_hooks=False):
    app = os.path.join(j2me, "app")
    if not os.path.isdir(app):
        die("not a J2ME-Loader checkout (no app/ dir): " + j2me)
    res_dir = os.path.join(app, "src", "midlet", "resources")
    libs_dir = os.path.join(app, "libs")
    os.makedirs(res_dir, exist_ok=True)
    os.makedirs(libs_dir, exist_ok=True)

    classes_jar = os.path.join(libs_dir, "game-classes.jar")
    n_classes = n_res = n_rewritten = 0
    with zipfile.ZipFile(jar) as zin:
        try:
            manifest = zin.read("META-INF/MANIFEST.MF").decode("utf-8", "replace")
        except KeyError:
            die("jar has no META-INF/MANIFEST.MF")
        with zipfile.ZipFile(classes_jar, "w", zipfile.ZIP_DEFLATED) as zout:
            for info in zin.infolist():
                if info.is_dir():
                    continue
                name = safe_rel(info.filename)
                if name.upper().startswith("META-INF/"):
                    continue  # manifest handled below; signatures are useless here
                data = zin.read(info.filename)
                if name.endswith(".class"):
                    if engine_hooks and name == "a.class":
                        data = patch_item_pickup(data)
                        print("item nitro/bintang kini dihapus saat diambil (tidak menempel)")
                    data, rep = rewrite_resource_calls(data)
                    if rep:
                        print("bytecode ditulis ulang: %s (%d panggilan getResourceAsStream)" % (name, rep))
                        n_rewritten += rep
                    if engine_hooks and name == "e.class":
                        data, hooked = redirect_methodrefs(data, [
                            ("e", "y", "()V", _HOOK_OWNER, "onRaceFrame"),
                            ("d", "a", "(II)V", _HOOK_OWNER, "onGameSound"),
                        ])
                        print("hook suara/balapan dipasang di e.class: %d methodref" % hooked)
                        if hooked != 2:
                            die("hook e.class tidak lengkap (harusnya 2, dapat %d)" % hooked)
                        data = patch_sound_menu(data)
                        print("menu suara dipasang: pertanyaan awal dilewati, SOUND 4 tingkat (Options + jeda)")
                    zout.writestr(name, data)
                    n_classes += 1
                else:
                    if engine_hooks and name == "TEXT.pak":
                        data = patch_text_pak(data)
                        print("TEXT.pak: label SOUND, teks About, string menu jeda diperbarui")
                    dest = os.path.join(res_dir, name)
                    os.makedirs(os.path.dirname(dest) or res_dir, exist_ok=True)
                    with open(dest, "wb") as f:
                        f.write(data)
                    n_res += 1

    if not re.search(r"(?im)^MIDlet-Name:\s*\S", manifest):
        die("manifest has no MIDlet-Name")
    if not re.search(r"(?im)^MIDlet-Version:\s*\S", manifest):
        manifest = manifest.rstrip("\r\n") + "\r\nMIDlet-Version: 1.0\r\n"
    if not manifest.endswith("\n"):
        manifest += "\r\n"
    meta_dir = os.path.join(res_dir, "MIDLET-META-INF")
    os.makedirs(meta_dir, exist_ok=True)
    write(os.path.join(meta_dir, "MANIFEST.MF"), manifest)

    print("jar split: %d classes, %d resource files" % (n_classes, n_res))
    print("getResourceAsStream ditulis ulang: %d panggilan" % n_rewritten)
    if n_classes == 0:
        die("jar contains no .class files")


def install_engine_sound(j2me, extra_java, sfx_dir, with_audio=True):
    """Salin SfxHook/EngineSound (+ file java lain) dan folder sfx/ ke assets."""
    pkg_dir = os.path.join(j2me, "app", "src", "main", "java",
                           "javax", "microedition", "shell")
    for f in extra_java:
        if not os.path.isfile(f):
            die("file java tidak ada: " + f)
        shutil.copyfile(f, os.path.join(pkg_dir, os.path.basename(f)))
    if not with_audio:
        print("kelas java dipasang: %d (file suara dilewati)" % len(extra_java))
        return
    # Folder sfx/ tidak wajib: kalau tidak ada (mis. file diunggah rata ke root repo),
    # cari .wav di folder skrip ini dan di folder kerja saat ini.
    if not os.path.isdir(sfx_dir):
        here = os.path.dirname(os.path.abspath(__file__))
        for cand in (here, os.getcwd()):
            if all(os.path.isfile(os.path.join(cand, n))
                   for n in ("engine_car.wav", "shift.wav", "nitro.wav")):
                print("folder sfx tidak ada, memakai file suara di: " + cand)
                sfx_dir = cand
                break
        else:
            die("folder sfx tidak ada dan engine_car.wav/shift.wav/nitro.wav tidak ada di root: " + sfx_dir)
    dest = os.path.join(j2me, "app", "src", "midlet", "assets", "sfx")
    os.makedirs(dest, exist_ok=True)
    names = sorted(x for x in os.listdir(sfx_dir) if x.lower().endswith((".wav", ".ogg", ".mp3")))
    for x in names:
        shutil.copyfile(os.path.join(sfx_dir, x), os.path.join(dest, x))
    for need in ("engine_car.wav", "shift.wav", "nitro.wav"):
        if need not in names:
            die("sfx/" + need + " tidak ditemukan")
    print("suara mesin dipasang: %d file di assets/sfx, %d kelas java" % (len(names), len(extra_java)))


def patch_gradle(j2me):
    app = os.path.join(j2me, "app")
    groovy = os.path.join(app, "build.gradle")
    kts = os.path.join(app, "build.gradle.kts")
    if os.path.isfile(groovy):
        path, is_kts = groovy, False
    elif os.path.isfile(kts):
        path, is_kts = kts, True
    else:
        print("isi app/:", sorted(os.listdir(app)))
        die("tidak ada app/build.gradle maupun app/build.gradle.kts")
    src = read(path)
    if "game-classes.jar" in src:
        print(os.path.basename(path) + " already patched")
        return
    if "midlet" not in src:
        print("PERINGATAN: kata 'midlet' tidak ada di " + path)
    if is_kts:
        dep = '    "midletImplementation"(files("libs/game-classes.jar"))\n'
    else:
        dep = "    midletImplementation files('libs/game-classes.jar')\n"
    src = src.rstrip() + (
        "\n\n// " + MARK + ": game classes for the midlet flavor\n"
        "dependencies {\n" + dep + "}\n"
    )
    write(path, src)
    print(os.path.basename(path) + " patched")


def patch_activity(j2me, overlay, keep_stock_vk, fill=False):
    pkg_dir = os.path.join(j2me, "app", "src", "main", "java",
                           "javax", "microedition", "shell")
    path = os.path.join(pkg_dir, "MicroActivity.java")
    if not os.path.isfile(path):
        die("MicroActivity.java not found at " + path)
    if not os.path.isfile(overlay):
        die("overlay not found: " + overlay)
    ov = read(overlay)
    ov, n = re.subn(r"FILL_SCREEN\s*=\s*(?:true|false);",
                    "FILL_SCREEN = %s;" % ("true" if fill else "false"), ov, count=1)
    if n != 1:
        die("token FILL_SCREEN tidak ditemukan di " + overlay)
    write(os.path.join(pkg_dir, "LandscapeControls.java"), ov)

    src = read(path)
    if MARK in src:
        print("MicroActivity already patched")
        return

    if "ORIENTATION_LANDSCAPE" not in src:
        die("ORIENTATION_LANDSCAPE constant not found in MicroActivity")

    # 1) always landscape (sensor landscape = both landscape directions)
    src, n = re.subn(
        r"(private\s+void\s+setOrientation\s*\(\s*int\s+orientation\s*\)\s*\{)",
        lambda m: m.group(1) + "\n\t\torientation = ORIENTATION_LANDSCAPE; // " + MARK,
        src, count=1)
    if n != 1:
        die("setOrientation(int) not found in MicroActivity")

    # 2) attach touch overlay once the MIDlet configuration is applied
    src, n = re.subn(
        r"(microLoader\.applyConfiguration\(\);)",
        lambda m: m.group(1) + "\n\t\tLandscapeControls.attach(this); // " + MARK,
        src, count=1)
    if n != 1:
        die("microLoader.applyConfiguration() not found in MicroActivity")

    # 3) optionally remove the stock virtual keyboard layer
    if not keep_stock_vk:
        src, n = re.subn(
            r"binding\.overlayView\.addLayer\(vk\);",
            "/* stock virtual keyboard layer disabled: " + MARK + " */",
            src, count=1)
        if n != 1:
            die("overlayView.addLayer(vk) not found in MicroActivity")

    write(path, src)
    print("MicroActivity patched (keep_stock_vk=%s)" % keep_stock_vk)


def patch_smoothing(j2me, enabled):
    path = os.path.join(j2me, "app", "src", "main", "java",
                        "javax", "microedition", "lcdui", "Canvas.java")
    if not os.path.isfile(path):
        die("Canvas.java not found at " + path)
    src = read(path)
    if "smoothing: " + MARK in src:
        print("Canvas already patched")
        return
    if not enabled:
        print("smoothing patch skipped")
        return
    # setFilterBitmap() feeds both the GL texture filter (GL_LINEAR/GL_NEAREST)
    # and CanvasWrapper's bitmap filter; force it on regardless of the profile.
    src, n = re.subn(
        r"(public\s+static\s+void\s+setFilterBitmap\s*\(\s*boolean\s+filter\s*\)\s*\{\s*)"
        r"Canvas\.filter\s*=\s*filter\s*;",
        lambda m: m.group(1) + "Canvas.filter = true; // smoothing: " + MARK,
        src, count=1)
    if n != 1:
        die("Canvas.setFilterBitmap(boolean) not found in Canvas.java")
    write(path, src)
    print("Canvas patched (bilinear smoothing forced on)")


def patch_fill_screen(j2me, enabled):
    """Atur skala canvas game di MicroLoader.applyConfiguration().

    enabled=True  -> skala tipe 2 = regangkan memenuhi layar (game tampak gepeng di landscape)
    enabled=False -> skala tipe 1 = fit proporsional 3:4, di tengah layar (tidak gepeng);
                     tombol sentuh ditaruh di ruang kosong kiri/kanan.
    Dipaksa di sini (bukan lewat default ProfileModel) karena profil lama yang sudah
    tersimpan tetap dipakai kalau APK dipasang menimpa.
    """
    path = os.path.join(j2me, "app", "src", "main", "java",
                        "javax", "microedition", "shell", "MicroLoader.java")
    if not os.path.isfile(path):
        die("MicroLoader.java not found at " + path)
    src = read(path)
    if "fill-screen: " + MARK in src:
        print("MicroLoader already patched")
        return
    src, n = re.subn(
        r"Canvas\.setBackgroundColor\(\s*params\.screenBackgroundColor\s*\);",
        "Canvas.setBackgroundColor(0x000000); // fill-screen: " + MARK,
        src, count=1)
    if n != 1:
        die("Canvas.setBackgroundColor(params.screenBackgroundColor) not found in MicroLoader")
    if enabled:
        repl = "Canvas.setScale(2, 2, 100); // fill-screen (stretch to full screen): "
    else:
        repl = "Canvas.setScale(params.screenGravity, 1, 100); // fit (proporsional): "
    src, n = re.subn(
        r"Canvas\.setScale\(\s*params\.screenGravity\s*,\s*params\.screenScaleType\s*,"
        r"\s*params\.screenScaleRatio\s*\);",
        lambda m: repl + MARK,
        src, count=1)
    if n != 1:
        die("Canvas.setScale(params...) not found in MicroLoader")
    write(path, src)
    print("MicroLoader patched (%s)" % ("game memenuhi layar (diregangkan)" if enabled
                                        else "game proporsional di tengah, tidak gepeng"))


def remove_samples(j2me):
    """Buang contoh bawaan flavor midlet supaya tidak ikut ter-build."""
    base = os.path.join(j2me, "app", "src", "midlet")
    for rel in ("java/com/example/porting/HelloMidlet.java",
                "resources/com/example/porting/sample.ext"):
        f = os.path.join(base, rel)
        if os.path.isfile(f):
            os.remove(f)
            print("contoh bawaan dibuang: " + rel)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--j2me", required=True, help="path to J2ME-Loader checkout")
    ap.add_argument("--jar", required=True, help="path to the game .jar")
    ap.add_argument("--overlay", default=os.path.join(
        os.path.dirname(os.path.abspath(__file__)), "..", "overlay",
        "LandscapeControls.java"))
    ap.add_argument("--keep-stock-vk", default="true")
    ap.add_argument("--smooth", default="true")
    ap.add_argument("--fill", default="true",
                    help="true = game memenuhi seluruh layar (diregangkan), false = tetap proporsional")
    ap.add_argument("--engine-sound", default="true",
                    help="true = pasang suara mesin/shift (butuh --extra-java dan --sfx)")
    ap.add_argument("--extra-java", action="append", default=[],
                    help="file .java tambahan untuk paket javax.microedition.shell (boleh berulang)")
    ap.add_argument("--sfx", default="sfx", help="folder berisi engine_car.wav, shift.wav, nitro.wav")
    ap.add_argument("--plain", default="false",
                    help="true = hanya embed game, tanpa patch landscape/overlay/filter (untuk uji)")
    args = ap.parse_args()

    keep = str(args.keep_stock_vk).strip().lower() in ("1", "true", "yes", "y")
    plain = str(args.plain).strip().lower() in ("1", "true", "yes", "y")
    engine = (not plain) and str(args.engine_sound).strip().lower() in ("1", "true", "yes", "y")
    # Hook e.y()/d.a(II) dan SfxHook/EngineSound dipasang pada SEMUA build non-plain,
    # karena LandscapeControls memakainya untuk mendeteksi mode menu/balapan.
    # Flag --engine-sound hanya mengatur apakah file WAV ikut dipasang (ada suara atau tidak).
    split_jar(args.j2me, args.jar, engine_hooks=not plain)
    patch_gradle(args.j2me)
    remove_samples(args.j2me)
    if str(args.plain).strip().lower() in ("1", "true", "yes", "y"):
        print("PLAIN build: patch activity/canvas dilewati")
        print("prepare: OK")
        return
    install_engine_sound(args.j2me, [os.path.abspath(x) for x in args.extra_java],
                         os.path.abspath(args.sfx), with_audio=engine)
    if not engine:
        print("suara mesin dimatikan (hook tetap aktif untuk deteksi mode kontrol)")
    fill = str(args.fill).strip().lower() in ("1", "true", "yes", "y")
    patch_activity(args.j2me, os.path.abspath(args.overlay), keep, fill)
    patch_smoothing(args.j2me, str(args.smooth).strip().lower() in ("1", "true", "yes", "y"))
    patch_fill_screen(args.j2me, fill)
    print("prepare: OK")


if __name__ == "__main__":
    main()
