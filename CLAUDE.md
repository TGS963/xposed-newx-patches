# X-Posed patches for NewX

Morphe patches that bring the X-Posed browser extension's badges and filters to the X Android app.
Fork of Sylonin/xposed-newx-patches.

- When the user asks to update the patches or the release, or whether X-Posed or piko changed, follow
  the `update-patches` skill in `.claude/skills/update-patches/SKILL.md`.
- `extensions/extension` is Java that runs inside X: filter logic, settings screens, badges.
  `patches` is Kotlin that runs while patching: it finds X's obfuscated code and inserts calls to
  `Hooks`. Read the working rules in `docs/HOOKS.md` before changing `patches` or `ModelBridge`.
- X-Posed is the reference for filter behaviour. Compare with its source, not with its README.
- Filters read only what X already loaded. Unknown data never matches.
- Tests: `./gradlew :extensions:extension:testDebugUnitTest`. Building needs JDK 21, the Android SDK
  and a GitHub token with `read:packages`. Without them, push to `dev` and let GitHub Actions build.
- Commit messages decide releases: `fix:` is a patch release, `feat:` a minor one, and `chore:`,
  `docs:` and `ci:` release nothing. `dev` makes pre-releases, `main` stable ones. The release job
  writes the version, `CHANGELOG.md`, `patches-bundle.json`, `patches-list.json` and the README's
  patch list. Don't edit those by hand.
- Never add Claude as a co-author, or any other Claude attribution, to commits, pull requests or releases.
- Never commit APKs, decompiled X code or keys.
- Keep the credits in `NOTICE` and `README.md`. The licence is GPLv3.
