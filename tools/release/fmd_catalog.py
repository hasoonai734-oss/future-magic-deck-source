#!/usr/bin/env python3
"""Write the Future Magic Deck update catalog (catalog.json) for one published APK.

The app (AppUpdates.kt) reads https://raw.githubusercontent.com/<repo>/main/catalog.json and only accepts
it when schema, sourceRepo and ciRepo match, the APK's package is com.futuremagic.deck, the signer is the
Future Magic release key, and the download URL is a GitHub release asset of <repo>.

Usage:
  fmd_catalog.py --apk future-magic-deck-0.1-test22.apk --tag v0.1-test22 --commit <sha> \
      --version 0.1-test22 --version-code 40 [--title ...] [--summary ...] > catalog.json
Then commit catalog.json to the main branch of the repo (needs the owner's go-ahead; nothing here publishes).
"""
import argparse
import hashlib
import json
import os
import sys
import time

REPO = "hasoonai734-oss/future-magic-deck-apk"
PACKAGE = "com.futuremagic.deck"


def main():
    p = argparse.ArgumentParser()
    p.add_argument("--apk", required=True)
    p.add_argument("--tag", required=True)
    p.add_argument("--commit", required=True)
    p.add_argument("--version", required=True)
    p.add_argument("--version-code", type=int, required=True)
    p.add_argument("--signer", default=open(os.path.join(os.path.dirname(__file__), "../../keystore/release-signer.sha256")).read().strip())
    p.add_argument("--title", default="")
    p.add_argument("--summary", default="")
    p.add_argument("--published-at", type=int, default=int(time.time() * 1000))
    a = p.parse_args()
    data = open(a.apk, "rb").read()
    name = os.path.basename(a.apk)
    release = {
        "tag": a.tag,
        "title": a.title or "Future Magic Deck " + a.version,
        "summary": a.summary,
        "commit": a.commit,
        "pr": 0,
        "version": a.version,
        "versionCode": a.version_code,
        "publishedAt": a.published_at,
        "builtAt": a.published_at,
        "url": "https://github.com/%s/releases/tag/%s" % (REPO, a.tag),
        "apks": {
            PACKAGE: {
                "name": name,
                "url": "https://github.com/%s/releases/download/%s/%s" % (REPO, a.tag, name),
                "size": len(data),
                "sha256": hashlib.sha256(data).hexdigest(),
                "packageName": PACKAGE,
                "versionCode": a.version_code,
                "signerSha256": a.signer.lower(),
            }
        },
    }
    catalog = {"schema": 1, "sourceRepo": REPO, "ciRepo": REPO, "stable": release, "tests": [], "previews": []}
    json.dump(catalog, sys.stdout, indent=2)
    sys.stdout.write("\n")


if __name__ == "__main__":
    main()
