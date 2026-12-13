"""Check the release manifest and inventory every uncompressed APK member."""
import hashlib
import json
import re
import sys
from pathlib import Path, PurePosixPath
from xml.etree import ElementTree
from zipfile import ZipFile

ANDROID = "{http://schemas.android.com/apk/res/android}"
PERMISSIONS = {"android.permission." + name for name in (
    "INTERNET", "ACCESS_WIFI_STATE", "CHANGE_WIFI_STATE", "CHANGE_WIFI_MULTICAST_STATE",
    "ACCESS_NETWORK_STATE", "FOREGROUND_SERVICE", "FOREGROUND_SERVICE_CONNECTED_DEVICE",
    "WAKE_LOCK", "VIBRATE", "POST_NOTIFICATIONS",
)} | {"dev.signal.remote.DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION"}
COMPONENTS = {
    ("activity", "dev.signal.remote.MainActivity", "true"),
    ("service", "dev.signal.remote.service.RemoteConnectionService", "false"),
    ("provider", "androidx.startup.InitializationProvider", "false"),
}

apk, manifest_file, source_commit = sys.argv[1:]
manifest = ElementTree.parse(manifest_file).getroot()
application = manifest.find("application")
if manifest.get("package") != "dev.signal.remote" or application is None:
    sys.exit("Unexpected package")
if any(application.get(ANDROID + name) == "true" for name in ("allowBackup", "debuggable", "testOnly")):
    sys.exit("Unexpected application security flag")
permissions = {node.get(ANDROID + "name") for node in manifest if node.tag.startswith("uses-permission")}
if permissions != PERMISSIONS:
    sys.exit(f"Permission list changed: {sorted(permissions ^ PERMISSIONS)}")
components = {
    (node.tag, node.get(ANDROID + "name"), node.get(ANDROID + "exported"))
    for node in application
    if node.tag in {"activity", "activity-alias", "service", "provider", "receiver"}
}
if components != COMPONENTS or manifest.find("instrumentation") is not None:
    sys.exit(f"Component list changed: {sorted(components ^ COMPONENTS, key=str)}")

members = {}
with ZipFile(apk) as archive:
    version_control = archive.read("META-INF/version-control-info.textproto").decode("utf-8")
    if f'revision: "{source_commit}"' not in version_control:
        sys.exit("APK source metadata does not match the GitHub checkout")
    for entry in archive.infolist():
        name = entry.filename
        if entry.is_dir() or name in members or name.startswith("/") or "\\" in name or ".." in PurePosixPath(name).parts:
            sys.exit(f"Unexpected APK member: {name}")
        data = archive.read(entry)
        native = re.fullmatch(r"lib/(arm64-v8a|armeabi-v7a|x86|x86_64)/libandroidx\.graphics\.path\.so", name)
        if native and not data.startswith(b"\x7fELF"):
            sys.exit(f"Invalid native library: {name}")
        if name == "classes.dex" and not data.startswith(b"dex\n"):
            sys.exit("Invalid classes.dex")
        nested_code = PurePosixPath(name).suffix.lower() in {".dex", ".jar", ".apk", ".so", ".exe", ".dll", ".sh", ".zip"}
        if (nested_code or data.startswith((b"dex\n", b"\x7fELF", b"PK\x03\x04"))) and name != "classes.dex" and not native:
            sys.exit(f"Unexpected bundled code or archive: {name}")
        members[name] = {"bytes": len(data), "sha256": hashlib.sha256(data).hexdigest()}
if not {"classes.dex", "AndroidManifest.xml", "resources.arsc"} <= members.keys():
    sys.exit("Missing APK members")
print(json.dumps({
    "sourceCommit": source_commit,
    "apkSha256": hashlib.sha256(Path(apk).read_bytes()).hexdigest(),
    "permissions": sorted(permissions),
    "components": sorted(components),
    "members": members,
}, sort_keys=True, indent=2))
