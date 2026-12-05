## UI copy
- No explanatory subtext under choices whose meaning users already know. For example, the server picker shows each service's logo and name only, with no line describing what Audiobookshelf or BookOrbit are. People know why they use their own server.
- Add a supporting line only when it tells the user something they couldn't guess from the label, such as a consequence or a format hint.

## Versioning
Ohrbit uses semantic versioning: `versionName` and `versionCode` in `app/build.gradle.kts`.
- Bugfix release: bump the patch version without asking (0.4.1 → 0.4.2).
- New features: bump the minor version without asking (0.4.1 → 0.5.0).
- Major version (1.0.0 and later majors): always ask the user first.
- Increase `versionCode` by 1 with every version bump.
- Make sure that all versioning is synced between the local copy and the github tags. 

## Commit Messages
- Commit messages should succinctly describe what changed and never just contain the new version 
number. The verison number should only appear in github tags

