# Obtainium Community Catalog Entry

Submit via Pull Request to: <https://github.com/ImranR98/apps.obtainium.imranr.dev>

Add a file at `public/data/apps/io.github.rithubaran1995_eng.pocketdroid.json` (4-space indentation, exact key ordering, trailing newline):

```json
{
    "configs": [
        {
            "id": "io.github.rithubaran1995_eng.pocketdroid",
            "url": "https://github.com/rithubaran1995-eng/PocketDroid",
            "author": "rithubaran1995-eng",
            "name": "Pocket Droid",
            "additionalSettings": "{\"apkFilterRegEx\":\"arm64-v8a\\\\.apk$\"}"
        }
    ],
    "icon": "https://raw.githubusercontent.com/rithubaran1995-eng/PocketDroid/main/fastlane/metadata/android/en-US/images/icon.png",
    "categories": [
        "system"
    ],
    "description": {
        "en": "Run a sandboxed Alpine Linux environment on Android using PRoot (no root required) and host self-hosted services such as n8n 24/7 from a Material 3 UI."
    }
}
```

*(Note: verify the target subfolder convention — e.g. `public/data/apps/` vs `public/data/apps/complex/` — against the latest `CONTRIBUTING.md` / existing files in `ImranR98/apps.obtainium.imranr.dev` before opening the PR.)*
