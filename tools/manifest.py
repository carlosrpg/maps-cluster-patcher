"""Edits of the binary AndroidManifest.xml, used by assemble.py: a permission, the version name and microG's entries."""
import struct

RES_STRING_POOL, RES_XML_START_ELEMENT, RES_XML_RESOURCE_MAP, RES_TABLE_PACKAGE = 0x1, 0x102, 0x180, 0x200
UTF8, TYPE_STRING = 0x100, 0x03
PERMISSION_ELEMENTS = {"permission", "permission-group", "permission-tree", "uses-permission", "uses-permission-sdk-23"}
PERMISSION_ATTRS = {"permission", "readPermission", "writePermission"}


def _chunks(d, start, end):
    o = start
    while o < end:
        t, h, sz = struct.unpack_from("<HHI", d, o)
        yield o, t, h, sz
        o += sz


def _read_pool(d, o):
    _, h, sz, count, styles, flags, s_start, _ = struct.unpack_from("<HHIIIIII", d, o)
    assert styles == 0, "styled strings in a manifest pool"
    out = []
    for i in range(count):
        p = o + s_start + struct.unpack_from("<I", d, o + h + 4 * i)[0]
        if flags & UTF8:
            p += 2 if d[p] & 0x80 else 1                       # utf-16 length
            n = (d[p] & 0x7f) << 8 | d[p + 1] if d[p] & 0x80 else d[p]
            p += 2 if d[p] & 0x80 else 1
            out.append(d[p:p + n].decode("utf-8", "surrogatepass"))
        else:
            n = struct.unpack_from("<H", d, p)[0]
            if n & 0x8000:
                n = (n & 0x7fff) << 16 | struct.unpack_from("<H", d, p + 2)[0]; p += 2
            out.append(d[p + 2:p + 2 + 2 * n].decode("utf-16-le", "surrogatepass"))
    return out, flags


def _build_pool(strings, flags):
    data, offs = bytearray(), []
    for s in strings:
        offs.append(len(data))
        if flags & UTF8:
            b = s.encode("utf-8", "surrogatepass")
            for n in (len(s.encode("utf-16-le", "surrogatepass")) // 2, len(b)):
                data += bytes([0x80 | n >> 8, n & 0xff]) if n > 0x7f else bytes([n])
            data += b + b"\0"
        else:
            b = s.encode("utf-16-le", "surrogatepass")
            assert len(b) // 2 < 0x8000
            data += struct.pack("<H", len(b) // 2) + b + b"\0\0"
    while len(data) % 4:
        data += b"\0"
    s_start = 28 + 4 * len(offs)
    body = struct.pack(f"<{len(offs)}I", *offs) + bytes(data)
    return struct.pack("<HHIIIIII", RES_STRING_POOL, 28, 28 + len(body), len(offs), 0, flags, s_start, 0) + body


def add_permission(d, name):
    """Binary AndroidManifest.xml with <uses-permission android:name=name/> added (unchanged if already there)."""
    return add_element(d, "uses-permission", {"name": name})


def add_element(d, elem, attrs, parent=None):
    """Binary AndroidManifest.xml with an empty <elem> whose string attributes are attrs ({name: value}) added.

    A copy of an existing empty element with exactly those attributes (of any type; under <parent> if given) is
    inserted after the original, its values made strings appended to the pool. Unchanged if an <elem> with the
    first attribute's value already exists.
    """
    d = bytearray(d)
    _, h, _ = struct.unpack_from("<HHI", d, 0)
    pool_at = strings = flags = None
    first, first_value = next(iter(attrs.items()))
    found, stack = None, []
    for o, t, ch, sz in _chunks(d, h, len(d)):
        if t == RES_STRING_POOL:
            pool_at, (strings, flags) = (o, sz), _read_pool(d, o)
        elif t == 0x103:
            stack.pop()
        elif t == RES_XML_START_ELEMENT:
            name = strings[struct.unpack_from("<I", d, o + 20)[0]]
            up = stack[-1] if stack else None
            stack.append(name)
            if name != elem:
                continue
            a_start, a_size, a_count = struct.unpack_from("<HHH", d, o + 24)
            at = {strings[struct.unpack_from("<I", d, o + 16 + a_start + a_size * i + 4)[0]]: o + 16 + a_start + a_size * i
                  for i in range(a_count)}
            if first in at and d[at[first] + 15] == TYPE_STRING and strings[struct.unpack_from("<i", d, at[first] + 8)[0]] == first_value:
                return bytes(d)
            end_type = struct.unpack_from("<H", d, o + sz)[0]
            if found is None and set(at) == set(attrs) and end_type == 0x103 and parent in (None, up):
                found = o, sz, at
    assert found, f"no empty <{elem}> with attributes {sorted(attrs)} to copy"
    o, sz, at = found
    end = o + sz + struct.unpack_from("<HHI", d, o + sz)[2]   # the element is empty: its end follows
    copy = bytearray(d[o:end])
    for name, value in attrs.items():
        strings.append(value)
        struct.pack_into("<i", copy, at[name] - o + 8, len(strings) - 1)    # raw value
        copy[at[name] - o + 15] = TYPE_STRING                               # typed value: a string ...
        struct.pack_into("<I", copy, at[name] - o + 16, len(strings) - 1)   # ... at this pool index
    p, psz = pool_at
    out = d[:p] + _build_pool(strings, flags) + d[p + psz:end] + copy + d[end:]
    struct.pack_into("<I", out, 4, len(out))
    return bytes(out)


TYPE_INT_DEC, TYPE_INT_BOOLEAN = 0x10, 0x12
RES_XML_END_ELEMENT = 0x103


def copy_activity(d, source, new_name):
    """Binary AndroidManifest.xml with a copy of <activity android:name=source> named new_name, inserted after it:
    same attributes (theme, configChanges, ...) but android:launchMode standard and android:exported true, and none
    of its children (intent filters, meta-data). Unchanged if new_name is already declared."""
    d = bytearray(d)
    _, h, _ = struct.unpack_from("<HHI", d, 0)
    pool_at = strings = flags = None
    found = None
    depth = 0
    for o, t, ch, sz in _chunks(d, h, len(d)):
        if t == RES_STRING_POOL:
            pool_at, (strings, flags) = (o, sz), _read_pool(d, o)
        elif t == RES_XML_START_ELEMENT:
            depth += 1
            if found or strings[struct.unpack_from("<I", d, o + 20)[0]] != "activity":
                continue
            a_start, a_size, a_count = struct.unpack_from("<HHH", d, o + 24)
            at = {strings[struct.unpack_from("<I", d, o + 16 + a_start + a_size * i + 4)[0]]: o + 16 + a_start + a_size * i
                  for i in range(a_count)}
            if "name" not in at or d[at["name"] + 15] != TYPE_STRING:
                continue
            name = strings[struct.unpack_from("<i", d, at["name"] + 8)[0]]
            if name == new_name:
                return bytes(d)
            if name == source:
                found = [o, sz, at, depth]
        elif t == RES_XML_END_ELEMENT:
            if found and len(found) == 4 and depth == found[3]:
                found.append((o, sz))   # the source activity's own end tag
            depth -= 1
    assert found and len(found) == 5, f"no <activity android:name={source}>"
    o, sz, at, _, (e, esz) = found
    for a in ("launchMode", "exported"):
        assert a in at, f"<activity {source}> has no android:{a} to set"
    end = e + esz
    copy = bytearray(d[o:o + sz] + d[e:end])
    strings.append(new_name)
    struct.pack_into("<i", copy, at["name"] - o + 8, len(strings) - 1)
    struct.pack_into("<I", copy, at["name"] - o + 16, len(strings) - 1)
    for a, kind, value in (("launchMode", TYPE_INT_DEC, 0), ("exported", TYPE_INT_BOOLEAN, 0xFFFFFFFF)):
        struct.pack_into("<i", copy, at[a] - o + 8, -1)     # no raw string value
        copy[at[a] - o + 15] = kind
        struct.pack_into("<I", copy, at[a] - o + 16, value)
    p, psz = pool_at
    out = d[:p] + _build_pool(strings, flags) + d[p + psz:end] + copy + d[end:]
    struct.pack_into("<I", out, 4, len(out))
    return bytes(out)


def add_microg(d, signature, vendor="app.revanced"):
    """Binary AndroidManifest.xml set up for microG (<vendor>.android.gms), as ReVanced/Morphe's GmsCore patch does.

    microG reads the spoof meta-data and talks to Google as the original app: its package name (the manifest's
    package, so call this before rename_manifest) and signature (the SHA-1 of its certificate, 40 hex). Adds microG
    to <queries> and moves the c2dm (push) permission and action names to microG's.
    """
    package = _manifest_package(d)
    gms = vendor + ".android.gms"
    for name, value in ((gms + ".SPOOFED_PACKAGE_NAME", package), (gms + ".SPOOFED_PACKAGE_SIGNATURE", signature),
                        ("app.revanced.MICROG_PACKAGE_NAME", gms)):
        d = add_element(d, "meta-data", {"name": name, "value": value}, parent="application")
    d = add_element(d, "package", {"name": gms}, parent="queries")
    d = add_permission(d, vendor + ".org.microg.gms.EXTENDED_ACCESS")   # MicrogSignIn asks for it
    return _map_pool(d, lambda s: vendor + s[10:] if s.startswith("com.google.android.c2dm") else s)


def _manifest_package(d):
    _, h, _ = struct.unpack_from("<HHI", d, 0)
    for o, t, ch, sz in _chunks(d, h, len(d)):
        if t == RES_STRING_POOL:
            strings, _ = _read_pool(d, o)
        elif t == RES_XML_START_ELEMENT:
            a_start, a_size, a_count = struct.unpack_from("<HHH", d, o + 24)
            for i in range(a_count):
                a = o + 16 + a_start + a_size * i
                if strings[struct.unpack_from("<I", d, a + 4)[0]] == "package":
                    return strings[struct.unpack_from("<i", d, a + 8)[0]]
    raise AssertionError("no package in the manifest")


def _map_pool(d, fn):
    """Binary XML with every string of its pool passed through fn (all references to a string change with it)."""
    _, h, _ = struct.unpack_from("<HHI", d, 0)
    for o, t, ch, sz in _chunks(d, h, len(d)):
        if t == RES_STRING_POOL:
            strings, flags = _read_pool(d, o)
            out = bytearray(d[:o] + _build_pool([fn(s) for s in strings], flags) + d[o + sz:])
            struct.pack_into("<I", out, 4, len(out))
            return bytes(out)
    raise AssertionError("no string pool")


def set_version_name(d, name):
    """Binary AndroidManifest.xml with <manifest android:versionName> set to name (a string appended to the pool)."""
    d = bytearray(d)
    _, h, _ = struct.unpack_from("<HHI", d, 0)
    pool_at = strings = flags = None
    for o, t, ch, sz in _chunks(d, h, len(d)):
        if t == RES_STRING_POOL:
            pool_at, (strings, flags) = (o, sz), _read_pool(d, o)
        elif t == RES_XML_START_ELEMENT:
            assert strings[struct.unpack_from("<I", d, o + 20)[0]] == "manifest", "manifest is not the first element"
            a_start, a_size, a_count = struct.unpack_from("<HHH", d, o + 24)
            for i in range(a_count):
                a = o + 16 + a_start + a_size * i
                if strings[struct.unpack_from("<I", d, a + 4)[0]] == "versionName":
                    assert d[a + 15] == TYPE_STRING, "versionName is not a plain string"
                    strings.append(name)
                    struct.pack_into("<i", d, a + 8, len(strings) - 1)
                    struct.pack_into("<I", d, a + 16, len(strings) - 1)
                    p, psz = pool_at
                    out = d[:p] + _build_pool(strings, flags) + d[p + psz:]
                    struct.pack_into("<I", out, 4, len(out))
                    return bytes(out)
            raise AssertionError("no versionName on <manifest>")
    raise AssertionError("no manifest element")
