"""AES-256 zip of the private APK, so it can travel through a public repository without exposing the keys inside it."""
import os, sys
import pyzipper

src, dst = sys.argv[1], sys.argv[2]
with pyzipper.AESZipFile(dst, "w", compression=pyzipper.ZIP_STORED, encryption=pyzipper.WZ_AES) as z:
    z.setpassword(os.environ["APK_PASSWORD"].encode())
    z.setencryption(pyzipper.WZ_AES, nbits=256)
    z.write(src, "freefall.apk")
print("encrypted", os.path.getsize(dst), "bytes")
