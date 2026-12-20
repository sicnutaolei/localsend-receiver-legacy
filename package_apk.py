import os
import zipfile

root = os.path.dirname(os.path.abspath(__file__))
build = os.path.join(root, 'build')
base_apk = os.path.join(build, 'base.apk')
unsigned_apk = os.path.join(build, 'unsigned.apk')

with zipfile.ZipFile(base_apk) as zin, \
     zipfile.ZipFile(unsigned_apk, 'w', zipfile.ZIP_DEFLATED) as zout:
    for item in zin.infolist():
        zout.writestr(item, zin.read(item.filename))
    zout.write(os.path.join(build, 'dex', 'classes.dex'), 'classes.dex')
    for name in ('device-key.p8', 'device-cert.der'):
        zout.write(os.path.join(root, 'assets', name), 'assets/' + name)
    aar = os.path.join(root, 'libs', 'conscrypt-android-2.5.2.aar')
    with zipfile.ZipFile(aar) as archive:
        zout.writestr('lib/armeabi-v7a/libconscrypt_jni.so',
                      archive.read('jni/armeabi-v7a/libconscrypt_jni.so'))

print('packaged', unsigned_apk)
