#!/usr/bin/env python3
"""Validate releases and prepare assets without external Python dependencies."""
import argparse
import base64
import binascii
import hashlib
import os
from pathlib import Path
import re
import shutil
import sys
import zipfile

ROOT = Path(__file__).resolve().parents[1]
VERSION = re.compile(r"(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)\.(?:0|[1-9][0-9]*)", re.ASCII)


def read_version(root=ROOT):
    values = {}
    for line in (root / "version.properties").read_text(encoding="utf-8").splitlines():
        if not line.strip() or line.lstrip().startswith("#"):
            continue
        key, separator, value = line.partition("=")
        key, value = key.strip(), value.strip()
        if not separator or key in values:
            raise ValueError("Invalid or duplicate version property")
        values[key] = value
    if set(values) != {"versionName", "versionCode"}:
        raise ValueError("version.properties must contain versionName and versionCode")
    name, code = values["versionName"], values["versionCode"]
    if not VERSION.fullmatch(name):
        raise ValueError("versionName must be a stable MAJOR.MINOR.PATCH version")
    if not re.fullmatch(r"[1-9][0-9]*", code) or not 1 <= int(code) <= 2100000000:
        raise ValueError("versionCode must be between 1 and 2100000000")
    return name, int(code)


def check_tag(tag, root=ROOT):
    name, code = read_version(root)
    if tag != "v" + name:
        raise ValueError("Tag must exactly match v" + name + " from version.properties")
    return name, code


def write_keystore(path, encoded):
    if not encoded:
        raise ValueError("ANDROID_KEYSTORE_BASE64 is missing")
    try:
        data = base64.b64decode("".join(encoded.split()), validate=True)
    except (ValueError, binascii.Error):
        raise ValueError("ANDROID_KEYSTORE_BASE64 is invalid") from None
    if not data:
        raise ValueError("The signing keystore is empty")
    # No key material or passwords are logged or written to the repository.
    descriptor = os.open(path, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600)
    with os.fdopen(descriptor, "wb") as output:
        output.write(data)


def package_apk(apk, output, root=ROOT):
    version, _ = read_version(root)
    apk, output = Path(apk), Path(output)
    with zipfile.ZipFile(apk) as archive:
        if "AndroidManifest.xml" not in archive.namelist() or "classes.dex" not in archive.namelist():
            raise ValueError("Input is not an Android application APK")
    output.mkdir(parents=True, exist_ok=True)
    target = output / ("file-bridge-" + version + ".apk")
    if target.exists() or (output / "SHA256SUMS").exists():
        raise ValueError("Release output already exists; use a fresh directory")
    shutil.copyfile(apk, target)
    digest = hashlib.sha256(target.read_bytes()).hexdigest()
    (output / "SHA256SUMS").write_text(digest + "  " + target.name + "\n", encoding="utf-8")
    return target


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    commands = parser.add_subparsers(dest="command", required=True)
    check = commands.add_parser("check")
    check.add_argument("--tag")
    key = commands.add_parser("keystore")
    key.add_argument("path", type=Path)
    package = commands.add_parser("package")
    package.add_argument("--apk", required=True, type=Path)
    package.add_argument("--output", required=True, type=Path)
    args = parser.parse_args()
    try:
        if args.command == "check":
            name, code = check_tag(args.tag) if args.tag is not None else read_version()
            print("Version " + name + " (Android code " + str(code) + ")")
        elif args.command == "keystore":
            write_keystore(args.path, os.environ.get("ANDROID_KEYSTORE_BASE64"))
        else:
            print(package_apk(args.apk, args.output).name)
    except (ValueError, OSError, zipfile.BadZipFile) as error:
        parser.exit(1, "Release preparation failed: " + str(error) + "\n")


if __name__ == "__main__":
    main()
