"""Pure-Python stand-in for the `msgpack` package (Chaquopy cannot compile its C extension).

Only what Freefall's dexter pointer wire uses: packb / unpackb for nil, bool, int, float,
str, bin, array and map. Byte-for-byte compatible with msgpack-python for those types.
"""
import struct


class UnpackException(Exception):
    pass


class ExtraData(UnpackException):
    pass


def packb(obj, use_bin_type=True, **_ignored):
    out = bytearray()
    _pack(obj, out, use_bin_type)
    return bytes(out)


def _pack(o, out, use_bin_type):
    if o is None:
        out.append(0xC0)
    elif o is True:
        out.append(0xC3)
    elif o is False:
        out.append(0xC2)
    elif isinstance(o, int):
        if 0 <= o <= 0x7F:
            out.append(o)
        elif -32 <= o < 0:
            out.append(o & 0xFF)
        elif 0 <= o <= 0xFF:
            out += b"\xcc" + struct.pack(">B", o)
        elif 0 <= o <= 0xFFFF:
            out += b"\xcd" + struct.pack(">H", o)
        elif 0 <= o <= 0xFFFFFFFF:
            out += b"\xce" + struct.pack(">I", o)
        elif 0 <= o <= 0xFFFFFFFFFFFFFFFF:
            out += b"\xcf" + struct.pack(">Q", o)
        elif -0x80 <= o < 0:
            out += b"\xd0" + struct.pack(">b", o)
        elif -0x8000 <= o < 0:
            out += b"\xd1" + struct.pack(">h", o)
        elif -0x80000000 <= o < 0:
            out += b"\xd2" + struct.pack(">i", o)
        elif -0x8000000000000000 <= o < 0:
            out += b"\xd3" + struct.pack(">q", o)
        else:
            raise OverflowError("Integer value out of range")
    elif isinstance(o, float):
        out += b"\xcb" + struct.pack(">d", o)
    elif isinstance(o, str):
        b = o.encode("utf-8")
        n = len(b)
        if n <= 31:
            out.append(0xA0 | n)
        elif n <= 0xFF:
            out += b"\xd9" + struct.pack(">B", n)
        elif n <= 0xFFFF:
            out += b"\xda" + struct.pack(">H", n)
        else:
            out += b"\xdb" + struct.pack(">I", n)
        out += b
    elif isinstance(o, (bytes, bytearray, memoryview)):
        b = bytes(o)
        n = len(b)
        if not use_bin_type:
            return _pack(b.decode("latin-1"), out, use_bin_type)
        if n <= 0xFF:
            out += b"\xc4" + struct.pack(">B", n)
        elif n <= 0xFFFF:
            out += b"\xc5" + struct.pack(">H", n)
        else:
            out += b"\xc6" + struct.pack(">I", n)
        out += b
    elif isinstance(o, (list, tuple)):
        n = len(o)
        if n <= 15:
            out.append(0x90 | n)
        elif n <= 0xFFFF:
            out += b"\xdc" + struct.pack(">H", n)
        else:
            out += b"\xdd" + struct.pack(">I", n)
        for v in o:
            _pack(v, out, use_bin_type)
    elif isinstance(o, dict):
        n = len(o)
        if n <= 15:
            out.append(0x80 | n)
        elif n <= 0xFFFF:
            out += b"\xde" + struct.pack(">H", n)
        else:
            out += b"\xdf" + struct.pack(">I", n)
        for k, v in o.items():
            _pack(k, out, use_bin_type)
            _pack(v, out, use_bin_type)
    else:
        raise TypeError("can not serialize %r object" % type(o).__name__)


def unpackb(data, raw=False, strict_map_key=True, **_ignored):
    buf = bytes(data)
    value, pos = _unpack(buf, 0, raw, strict_map_key)
    if pos != len(buf):
        raise ExtraData("unpack(b) received extra data.")
    return value


def _need(buf, pos, n):
    if pos + n > len(buf):
        raise UnpackException("Unpack failed: incomplete input")


def _take(buf, pos, n):
    _need(buf, pos, n)
    return buf[pos:pos + n], pos + n


def _unpack(buf, pos, raw, strict):
    _need(buf, pos, 1)
    t = buf[pos]
    pos += 1
    if t <= 0x7F:
        return t, pos
    if t >= 0xE0:
        return t - 0x100, pos
    if 0xA0 <= t <= 0xBF:
        return _str(buf, pos, t & 0x1F, raw)
    if 0x90 <= t <= 0x9F:
        return _arr(buf, pos, t & 0x0F, raw, strict)
    if 0x80 <= t <= 0x8F:
        return _map(buf, pos, t & 0x0F, raw, strict)
    fixed = {
        0xCC: (">B", 1), 0xCD: (">H", 2), 0xCE: (">I", 4), 0xCF: (">Q", 8),
        0xD0: (">b", 1), 0xD1: (">h", 2), 0xD2: (">i", 4), 0xD3: (">q", 8),
        0xCA: (">f", 4), 0xCB: (">d", 8),
    }
    if t == 0xC0:
        return None, pos
    if t == 0xC2:
        return False, pos
    if t == 0xC3:
        return True, pos
    if t in fixed:
        fmt, n = fixed[t]
        b, pos = _take(buf, pos, n)
        return struct.unpack(fmt, b)[0], pos
    sizes = {0xD9: ">B", 0xDA: ">H", 0xDB: ">I", 0xC4: ">B", 0xC5: ">H", 0xC6: ">I",
             0xDC: ">H", 0xDD: ">I", 0xDE: ">H", 0xDF: ">I"}
    if t in sizes:
        fmt = sizes[t]
        b, pos = _take(buf, pos, struct.calcsize(fmt))
        n = struct.unpack(fmt, b)[0]
        if t in (0xD9, 0xDA, 0xDB):
            return _str(buf, pos, n, raw)
        if t in (0xC4, 0xC5, 0xC6):
            return _take(buf, pos, n)
        if t in (0xDC, 0xDD):
            return _arr(buf, pos, n, raw, strict)
        return _map(buf, pos, n, raw, strict)
    raise UnpackException("Unpack failed: unsupported type 0x%02x" % t)


def _str(buf, pos, n, raw):
    b, pos = _take(buf, pos, n)
    return (b if raw else b.decode("utf-8")), pos


def _arr(buf, pos, n, raw, strict):
    items = []
    for _ in range(n):
        v, pos = _unpack(buf, pos, raw, strict)
        items.append(v)
    return items, pos


def _map(buf, pos, n, raw, strict):
    d = {}
    for _ in range(n):
        k, pos = _unpack(buf, pos, raw, strict)
        if strict and not isinstance(k, (str, bytes)):
            raise ValueError("%s is not allowed for map key" % type(k).__name__)
        v, pos = _unpack(buf, pos, raw, strict)
        d[k] = v
    return d, pos
