"""Download the latest stable Google Maps for the car from APKMirror.

Usage: python -I apkmirror.py <out-dir> [downloaded.apk] | --version
Writes <out-dir>/maps-<version>.apk and prints the version last. With a file already downloaded from APKMirror (in
a browser, when it refuses this script), only the copy runs; the version is read from the file's name, as
APKMirror names it.

Picks the newest release that is not a beta/alpha, then its plain APK (not a bundle) with arm64-v8a and a minimum
Android the car (Android 11) meets, preferring the one with the most architectures (the "universal" nodpi APK also
runs on an x86_64 emulator), and follows the variant page to the download.
"""
import pathlib
import re
import shutil
import sys
import time
import urllib.error
import urllib.request

BASE = "https://www.apkmirror.com"
APP = "/apk/google-inc/maps/"
CAR_ANDROID = 11
UA = "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"


def get(path, referer=BASE + "/", tries=5):
    req = urllib.request.Request(path if path.startswith("http") else BASE + path,
                                 headers={"User-Agent": UA, "Referer": referer, "Accept-Language": "en"})
    for attempt in range(tries):
        try:
            with urllib.request.urlopen(req, timeout=120) as r:
                return r.read(), r.geturl()
        except urllib.error.HTTPError as e:
            # APKMirror's Cloudflare refuses some runner IPs for a while; a later try usually gets through
            if e.code not in (403, 429) and e.code < 500 or attempt == tries - 1:
                raise
            print(f"HTTP {e.code} on {req.full_url}, retrying", file=sys.stderr)
            time.sleep(30 * (attempt + 1))


def text(html):
    return " ".join(re.sub(r"<[^>]+>", " ", html).split())


def latest_release(tries=5):
    html = get(APP, tries=tries)[0].decode()
    for title, href in re.findall(r'<h5 title="([^"]+)"[^>]*>.*?class="fontBlack" href="([^"]+-release/)"', html, re.S):
        if not re.search(r"\b(beta|alpha)\b", title, re.I):
            return re.search(r"\d+(?:\.\d+)+", title).group(0), href
    raise SystemExit("no stable release on the APKMirror listing")


def variant(release_href):
    html = get(release_href)[0].decode()
    best = None
    for row in re.split(r'<div class="table-row headerFont">', html)[2:]:
        cells = re.findall(r'<div class="table-cell[^"]*">(.*?)</div>', row, re.S)
        link = re.search(r'href="([^"#]+-android-apk-download/)"', row)
        if len(cells) < 4 or not link or "BUNDLE" in row:
            continue
        arch, min_android = text(cells[1]), re.search(r"Android (\d+)", text(cells[2]))
        if arch != "universal" and "arm64-v8a" not in arch:
            continue
        if not min_android or int(min_android.group(1)) > CAR_ANDROID:
            continue
        rank = (arch == "universal", arch.count("+"))
        if best is None or rank > best[0]:
            best = (rank, link.group(1))
    if not best:
        raise SystemExit(f"no plain arm64-v8a APK for Android {CAR_ANDROID} in {release_href}")
    return best[1]


def download(variant_href, dest):
    html = get(variant_href)[0].decode()
    key_page = re.search(r'href="([^"]+/download/\?key=[^"]+)"', html).group(1).replace("&amp;", "&")
    html = get(key_page, BASE + variant_href)[0].decode()
    final = re.search(r'href="([^"]*download\.php\?[^"]+)"', html).group(1).replace("&amp;", "&")
    data, _ = get(final, BASE + key_page)
    assert data[:2] == b"PK", "download is not a zip (APKMirror answered with a page?)"
    dest.write_bytes(data)


def main(out_dir, local=None):
    out = pathlib.Path(out_dir)
    out.mkdir(parents=True, exist_ok=True)
    if local:
        named = re.search(r"_(\d+(?:\.\d+)+)[-_]", pathlib.Path(local).name)
        assert named, f"no version in the file name {local}"
        version = named.group(1)
        print(f"Maps {version}: {local}")
        shutil.copyfile(local, out / f"maps-{version}.apk")
    else:
        version, release = latest_release()
        href = variant(release)
        print(f"Maps {version}: {BASE}{href}")
        download(href, out / f"maps-{version}.apk")
    print(version)


if __name__ == "__main__":
    if sys.argv[1] == "--version":   # only name the latest stable version
        print(latest_release(tries=1)[0])   # asked by the pre-push hook: no waiting
    else:
        main(*sys.argv[1:3])
