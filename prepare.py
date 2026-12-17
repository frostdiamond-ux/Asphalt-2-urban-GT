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

  6. Diagnostik: MicroLoader mencatat (tag RESDIAG) apakah resource .pak ketemu
     lewat getResourceAsStream. Dijalankan juga pada --plain.
  7. Membuang contoh bawaan flavor midlet (HelloMidlet.java, sample.ext).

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


def split_jar(j2me, jar):
    app = os.path.join(j2me, "app")
    if not os.path.isdir(app):
        die("not a J2ME-Loader checkout (no app/ dir): " + j2me)
    res_dir = os.path.join(app, "src", "midlet", "resources")
    libs_dir = os.path.join(app, "libs")
    os.makedirs(res_dir, exist_ok=True)
    os.makedirs(libs_dir, exist_ok=True)

    classes_jar = os.path.join(libs_dir, "game-classes.jar")
    n_classes = n_res = 0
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
                    zout.writestr(name, data)
                    n_classes += 1
                else:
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
    if n_classes == 0:
        die("jar contains no .class files")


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


def patch_activity(j2me, overlay, keep_stock_vk):
    pkg_dir = os.path.join(j2me, "app", "src", "main", "java",
                           "javax", "microedition", "shell")
    path = os.path.join(pkg_dir, "MicroActivity.java")
    if not os.path.isfile(path):
        die("MicroActivity.java not found at " + path)
    if not os.path.isfile(overlay):
        die("overlay not found: " + overlay)
    shutil.copyfile(overlay, os.path.join(pkg_dir, "LandscapeControls.java"))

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


def remove_samples(j2me):
    """Buang contoh bawaan flavor midlet supaya tidak ikut ter-build."""
    base = os.path.join(j2me, "app", "src", "midlet")
    for rel in ("java/com/example/porting/HelloMidlet.java",
                "resources/com/example/porting/sample.ext"):
        f = os.path.join(base, rel)
        if os.path.isfile(f):
            os.remove(f)
            print("contoh bawaan dibuang: " + rel)


def patch_res_diag(j2me):
    """Diagnostik runtime (tag RESDIAG): bandingkan getResourceAsStream dari kelas
    MicroLoader vs kelas game (e, cMIDlet), di thread utama dan thread lain."""
    path = os.path.join(j2me, "app", "src", "main", "java",
                        "javax", "microedition", "shell", "MicroLoader.java")
    if not os.path.isfile(path):
        die("MicroLoader.java not found at " + path)
    src = read(path)
    if "res-diag: " + MARK in src:
        print("MicroLoader already patched")
        return
    anchor = re.compile(
        r'(\}\s*else\s*\{\s*)'
        r'(try\s*\(InputStream\s+stream\s*=\s*getClass\(\)\.getResourceAsStream'
        r'\("/MIDLET-META-INF/MANIFEST\.MF"\)\)\s*\{)')
    java = r"""// res-diag: __MARK__
			final String[] rdNames = {"/MIDLET-META-INF/MANIFEST.MF", "/CAR.pak", "/BGM.pak", "/dummy.hdp"};
			final Class<?>[] rdCls = new Class<?>[3];
			rdCls[0] = getClass();
			try {
				rdCls[1] = Class.forName("e", false, getClass().getClassLoader());
			} catch (Throwable t) {
				Log.w("RESDIAG", "forName(e) gagal: " + t);
			}
			try {
				rdCls[2] = Class.forName("cMIDlet", false, getClass().getClassLoader());
			} catch (Throwable t) {
				Log.w("RESDIAG", "forName(cMIDlet) gagal: " + t);
			}
			Runnable rdRun = new Runnable() {
				@Override
				public void run() {
					for (Class<?> rc : rdCls) {
						if (rc == null) continue;
						ClassLoader rl = rc.getClassLoader();
						for (String rn : rdNames) {
							try (InputStream ds = rc.getResourceAsStream(rn)) {
								Log.w("RESDIAG", Thread.currentThread().getName() + " | " + rc.getName()
										+ " | " + rn + " -> " + (ds == null ? "NULL" : "ok avail=" + ds.available())
										+ " | loader#" + System.identityHashCode(rl));
							} catch (Throwable t) {
								Log.w("RESDIAG", rc.getName() + " " + rn + " EXC " + t);
							}
						}
					}
				}
			};
			rdRun.run();
			Thread rdThread = new Thread(rdRun, "resdiag-thread");
			rdThread.start();
			try {
				rdThread.join(3000);
			} catch (Throwable ignored) {
			}
			""".replace("__MARK__", MARK)
    src, n = anchor.subn(lambda m: m.group(1) + java + m.group(2), src, count=1)
    if n != 1:
        die("blok else{ try(getResourceAsStream MANIFEST) } tidak ditemukan di MicroLoader")
    write(path, src)
    print("MicroLoader patched (RESDIAG logging)")


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--j2me", required=True, help="path to J2ME-Loader checkout")
    ap.add_argument("--jar", required=True, help="path to the game .jar")
    ap.add_argument("--overlay", default=os.path.join(
        os.path.dirname(os.path.abspath(__file__)), "..", "overlay",
        "LandscapeControls.java"))
    ap.add_argument("--keep-stock-vk", default="true")
    ap.add_argument("--smooth", default="true")
    ap.add_argument("--plain", default="false",
                    help="true = hanya embed game, tanpa patch landscape/overlay/filter (untuk uji)")
    args = ap.parse_args()

    keep = str(args.keep_stock_vk).strip().lower() in ("1", "true", "yes", "y")
    split_jar(args.j2me, args.jar)
    patch_gradle(args.j2me)
    remove_samples(args.j2me)
    patch_res_diag(args.j2me)
    if str(args.plain).strip().lower() in ("1", "true", "yes", "y"):
        print("PLAIN build: patch activity/canvas dilewati")
        print("prepare: OK")
        return
    patch_activity(args.j2me, os.path.abspath(args.overlay), keep)
    patch_smoothing(args.j2me, str(args.smooth).strip().lower() in ("1", "true", "yes", "y"))
    print("prepare: OK")


if __name__ == "__main__":
    main()
