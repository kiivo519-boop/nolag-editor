#!/usr/bin/env python3
"""Make the app's private signing key from one long secret, the same key every time.

The secret is a repository secret of the owner (SIGN_SECRET); neither it nor the key is written to the log or the
sources. Usage: SIGN_SECRET=... private_key.py <folder>, which gets key.pk8 and cert.der.
"""
import hashlib
import hmac
import os
import sys

P = 0xFFFFFFFF00000001000000000000000000000000FFFFFFFFFFFFFFFFFFFFFFFF
N = 0xFFFFFFFF00000000FFFFFFFFFFFFFFFFBCE6FAADA7179E84F3B9CAC2FC632551
G = (0x6B17D1F2E12C4247F8BCE6E563A440F277037D812DEB33A0F4A13945D898C296, 0x4FE342E2FE1A7F9B8EE7EB4A7C0F9E162BCE33576B315ECECBB6406837BF51F5)
NAME = "Soft Motion"


def add(a, b):
    if a is None or b is None:
        return a or b
    if a[0] == b[0] and (a[1] + b[1]) % P == 0:
        return None
    slope = (3 * a[0] * a[0] - 3) * pow(2 * a[1], -1, P) if a == b else (b[1] - a[1]) * pow(b[0] - a[0], -1, P)
    x = (slope * slope - a[0] - b[0]) % P
    return x, (slope * (a[0] - x) - a[1]) % P


def times(k, point):
    out = None
    while k:
        if k & 1:
            out = add(out, point)
        point = add(point, point)
        k >>= 1
    return out


def sign(key, message):
    """ECDSA with the number that RFC 6979 gives, so that the same message has the same signature."""
    digest = hashlib.sha256(message).digest()
    x, h = key.to_bytes(32, "big"), (int.from_bytes(digest, "big") % N).to_bytes(32, "big")
    v, k = b"\1" * 32, b"\0" * 32
    for mark in (b"\0", b"\1"):
        k = hmac.digest(k, v + mark + x + h, "sha256")
        v = hmac.digest(k, v, "sha256")
    while True:
        v = hmac.digest(k, v, "sha256")
        nonce = int.from_bytes(v, "big")
        if 0 < nonce < N:
            r = times(nonce, G)[0] % N
            s = pow(nonce, -1, N) * (int.from_bytes(digest, "big") + r * key) % N
            if r and s:
                return der(0x30, number(r) + number(s))
        k = hmac.digest(k, v + b"\0", "sha256")
        v = hmac.digest(k, v, "sha256")


def der(tag, body):
    size = len(body)
    return bytes([tag]) + (bytes([size]) if size < 128 else (lambda b: bytes([128 + len(b)]) + b)(size.to_bytes((size.bit_length() + 7) // 8, "big"))) + body


def number(value):
    return der(2, value.to_bytes(value.bit_length() // 8 + 1, "big"))


def main():
    secret = os.environ.get("SIGN_SECRET", "").strip()
    if len(secret) < 30 or len(set(secret)) < 12:
        sys.exit("SIGN_SECRET must have at least 30 characters, 12 of them different: this key can be guessed from a short one")
    seed = hashlib.scrypt(secret.encode(), salt=b"soft-motion apk signing 1", n=1 << 17, r=8, p=1, maxmem=1 << 28, dklen=48)
    key = int.from_bytes(seed, "big") % (N - 1) + 1
    x, y = times(key, G)
    public = b"\4" + x.to_bytes(32, "big") + y.to_bytes(32, "big")
    kind = der(0x30, bytes.fromhex("06072a8648ce3d0201") + bytes.fromhex("06082a8648ce3d030107"))
    ecdsa = der(0x30, bytes.fromhex("06082a8648ce3d040302"))
    who = der(0x30, der(0x31, der(0x30, bytes.fromhex("0603550403") + der(0x0C, NAME.encode()))))
    when = der(0x30, der(0x17, b"261201000000Z") + der(0x18, b"20761201000000Z"))
    spki = der(0x30, kind + der(3, b"\0" + public))
    body = der(0x30, der(0xA0, number(2)) + number(int.from_bytes(hashlib.sha256(public).digest()[:8], "big") | 1) + ecdsa + who + when + who + spki)
    cert = der(0x30, body + ecdsa + der(3, b"\0" + sign(key, body)))
    private = der(0x30, number(1) + der(4, key.to_bytes(32, "big")) + der(0xA1, der(3, b"\0" + public)))
    folder = sys.argv[1]
    os.makedirs(folder, mode=0o700, exist_ok=True)
    for name, data in (("key.pk8", der(0x30, number(0) + kind + der(4, private))), ("cert.der", cert)):
        with open(os.open(os.path.join(folder, name), os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600), "wb") as f:
            f.write(data)
    print("signing certificate SHA-256:", hashlib.sha256(cert).hexdigest())


if __name__ == "__main__":
    main()
