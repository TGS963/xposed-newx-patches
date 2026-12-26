# X-Posed Patches for NewX

[Morphe](https://morphe.software) patches that bring
[X-Posed](https://github.com/xaitax/x-account-location-device)'s account location badges and
country filters to the Compose-based X (Twitter) Android app ("NewX"). This is a fork of
[Sylonin/xposed-newx-patches](https://github.com/Sylonin/xposed-newx-patches) with the filters
X-Posed added in 5.0 and 5.1. That project is a port of
[AetherMagee/xposed-patches](https://github.com/AetherMagee/xposed-patches), which targets
the older X 12.19.1.

## Install

Add this repository as a patch source in Morphe Manager:
https://morphe.software/add-source?github=TGS963/xposed-newx-patches

Then patch the NewX APKM from APKMirror, version 12.50.0-prod.01 or newer. The patch refuses
older versions. Before this fork, 12.53.0-prod.01 was tested on its own and together with
[piko](https://github.com/crimera/piko) 3.13.0-dev.3, and 12.50.0-prod.01 together with piko
3.13.0-dev.1. The filters added in this fork, and settings import and export, have been tried on a
phone. piko's "NewX: Hide premium upsell" fails on 12.53, so turn it off there. piko
now contains the NewX patches of the archived piko-newx. Newer versions have not been tested.
The patch finds X's code by its structure, not by its obfuscated names, and stops with an
error instead of producing a broken app if something doesn't match.

## Features

- **Badges**: X-Posed's badge after names in post and reply headers, quotes, user lists, sheets,
  the profile page header, and messages (chat headers, the inbox and message requests): country
  flag, device icon, location-warning shield, and the circled-i. Device icons and the shield
  are on by default, as in X-Posed. X draws the badge as one of the name's badges, next to the
  verified badge.
- **Account sheet**: tap a badge for X-Posed's account card. It shows the profile picture,
  name and checkmark (blue, gold for organizations, grey for government), "Identity
  verified" and "Protected", the country, connection source and location accuracy, and
  followers, following and posts. Under "Account details" it lists when the account was
  created and its age, when it was verified, how often its handle changed, its affiliation
  with the organization's badge and link, and its user ID; tap the ID to copy a link to the
  account that keeps working after handle changes. X doesn't load media counts, so the card
  has none. Copy, save (to Pictures/X-Posed) or share the card as an image in X's current
  theme. From the sheet, highlight or hide posts from that country or from the account
  itself, or add the account to Always Show.
- **Share posts**: turn on "Show share button" in the badge settings for a button after the
  badge on posts. It makes an image of the post as X-Posed's evidence card: author, text,
  up to four photos, date and counts, and what X reports about the account's location and
  connection, with the post's link and the capture time in UTC. Copy, save or share the
  image. Under "Post on X", "Open in X" opens X's own post composer with the image attached
  and your text, as a quote of the post, a reply to it or a new post. Nothing is posted until
  you tap Post in X.
- **Filters**: highlight (default) or hide posts and replies, as in X-Posed's Blocking
  settings, by:
  - country, or X region label with optional member countries;
  - account, by permanent user ID, so it survives handle changes;
  - words or emoji in the display name or bio, and organization affiliation;
  - domains and exact URLs in the bio or website;
  - Parody, Commentary, Fan and government labels;
  - post language;
  - following count, total posts, and digits in the handle or display name;
  - account age, such as accounts newer than 30 days, and X's default profile picture;
  - X's location warning.

  A filtered quoted account only affects its quote card, and quotes ignore language and
  location-warning filters. In Hide mode the quote collapses to a notice that names the
  filters, with "Show". Your own posts are never filtered. A post you open is
  highlighted rather than hidden, unless an account filter matches it. People lists
  (followers, following, List members, search, suggestions) only highlight, so they stay
  complete.
- **Filter profiles**: named sets of filters to create, rename, delete and switch. Each
  signed-in X account remembers its profile; badge settings and the cache stay shared.
- **Hide or highlight per country**: give a filtered country its own choice from the menu beside
  it, for example hide one country and highlight another. Other countries follow the profile.
- **Filter behavior**: per profile, filter only replies below a post you open, limit country and
  region filters to accounts with a checkmark, keep Highlight in X List timelines while other timelines
  hide, and hide replies and quotes of filtered posts (with "Show post"). For every profile:
  take the country from the connection source ("Switzerland App Store") instead of the
  account location, and turn off filters on bios, links and counts.
- **Profile details in timelines**: while a saved filter needs the profile location, website
  or post count, X's timeline requests ask for them, so these filters work without opening
  each profile.
- **Always Show**: no filter applies to accounts on this list, by handle as in X-Posed, which
  adds its author @xaitax on first run. An option also exempts accounts you follow, when X
  reports the follow status.
- **No passive engagement**: impressions, viewing time, video views and opening of filtered
  posts aren't reported to X. Likes, replies and reposts still are.
- **Import and export**: save every filter profile and setting to a file, and load it on another
  phone. The files use X-Posed's own backup format, so they also move filters between this app
  and the browser extension, in both directions. The extension's cached accounts are not imported.
  A backup contains your filters and the user IDs of the X accounts that use each profile.
- **Settings and statistics**: badge style with a live preview, saved filters with search and
  undo, an editor for each filter type, highlight contrast, posts seen per country, cache hit
  rates and contributions, in pages styled like X's own. Open them from the account sheet.

A second patch, **Show posts blocked by local regulations**, is off unless you select it while
patching. X leaves some posts out in certain countries, such as sensitive posts in India. The
patch puts them back, so X shows them like any other post: with its own layout, image viewer and
video player, and with downloads allowed. On profiles it also adds sensitive posts that X leaves
out without a trace, under Posts, Media, Photos, Videos and Reposts. Liking, reposting,
replying and bookmarking go to X as usual, and X may refuse them, because it still withholds these
posts from you. It works with X in English, and
only for posts VxTwitter or FxTwitter can find. When those services are slow, pull down to
refresh after a few seconds.

Lookups go to the X-Posed community cache first, in batches of up to 100 handles. Misses
fall back to X's own "About this account" query, sent through the app's own signed-in
client. Fresh English results are contributed back to the cache, like the extension does.
Results are cached on the device for 60 days.

Badges show what X reports, not anyone's live location or the device used for a post. A
location warning is not proof of VPN use.

### Privacy

With the community cache on (default, can be turned off in settings), the handles of
accounts you see are sent to X-Posed's cache server (`x-posed-cache.xaitax.workers.dev`),
and what X reports about them is shared back. Your X session is never sent there. Filters are
stored on the device. Profile details read for filters (location, website, post count), post
languages, which post replies to which, and the names, pictures and counts the account sheet
shows are kept in memory only and are gone when X closes.
Asking X's timeline requests for profile details makes them larger but sends nothing new
about you; turn off "Use profile details" to keep X's requests unchanged. That setting also
turns off the account sheet's activity counts, which come from data X already loaded.

Opening the account sheet asks X's "About this account" once per account and session when
the sheet lacks the account's history, as X's own "About this account" page does. The sheet
loads profile pictures and affiliation badges from X's image server (`pbs.twimg.com`) and
keeps them in memory only. Card images are made on the device. Copy and Share hand them to
other apps through X's own file provider; Save adds them to Pictures/X-Posed.

With "Show posts blocked by local regulations" selected, FxTwitter (`api.fxtwitter.com`) gets the
ID of each blocked post X sends, and the account ID of profiles you open that seem to miss posts:
ones with sensitive posts, or with few posts on a page. VxTwitter (`api.vxtwitter.com`) gets the
IDs of posts FxTwitter doesn't give, and FxTwitter then gets their authors' handles. Both are third-party services that also see your IP address. Your X session is
never sent there. Pictures and videos load from X's own media servers. X's app keeps these posts
in its own timeline cache, like any other post, and the patch keeps up to 1,000 lookups for
up to 30 days, and which posts you bookmarked, on your phone.

Post cards use only what X already loaded for the post. The photos on them load from X's
image server. "Open in X" opens X's own composer and posts nothing by itself.

## Patches

<!-- PATCHES_START EXPANDED -->
> **[v5.2.0-dev.4](https://github.com/TGS963/xposed-newx-patches/releases/tag/v5.2.0-dev.4)**&nbsp;&nbsp;•&nbsp;&nbsp;`dev`&nbsp;&nbsp;•&nbsp;&nbsp;2 patches total
<details open>
<summary>📦 NewX&nbsp;&nbsp;•&nbsp;&nbsp;2 patches</summary>
<br>

| 💊&nbsp;Patch | 📜&nbsp;Description | ⚙️&nbsp;Options |
|----------|----------------|-----------|
| [Account location badges](#account-location-badges) | Shows X-Posed style country badges next to names, in profile and chat headers, and highlights or hides posts from chosen countries, without reporting passive engagement with them. Data comes from the X-Posed community cache, falling back to X's "About this account". Tap a badge for account details and settings. Posts can be shared as images. |  |
| [Show posts blocked by local regulations](#show-posts-blocked-by-local-regulations) | Shows posts X hides in your country like any other post, with X's own media viewer and downloads. Blocked posts are loaded from VxTwitter, and profiles that seem to miss posts from FxTwitter. These third-party services then see the post's or profile's ID and your IP address. Works with X in English. |  |

</details>

<!-- PATCHES_END -->

## Building

Requires JDK 21, the Android SDK and a GitHub token with `read:packages` for Morphe's
Gradle plugin.

```sh
GITHUB_ACTOR=<user> GITHUB_TOKEN=$(gh auth token) ./gradlew :patches:buildAndroid
```

The bundle is written to `patches/build/libs/patches-<version>.mpp`. With Nix, `devenv shell`
provides the toolchain and token. Unit tests for the filter logic run with
`./gradlew :extensions:extension:testDebugUnitTest`, and before every release. How the patch finds and hooks X's code is
described in [docs/HOOKS.md](docs/HOOKS.md).

The country, region and language tables in `CountryData.java` are generated from an X-Posed
checkout with `node tools/generate-country-data.mjs <checkout>`.

## Keeping it up to date

`node tools/check-upstreams.mjs` shows what changed in X-Posed, piko and Sylonin's port since the
versions recorded in `upstreams.json`. In Claude Code, ask Claude to "update the patches", or type
`/update-patches`: it follows
[.claude/skills/update-patches/SKILL.md](.claude/skills/update-patches/SKILL.md).

## Credits

Built on [X-Posed](https://github.com/xaitax/x-account-location-device) by Alexander Hagenah
(MIT): badge design, country, region and language tables, the filter rules and their matching,
icons and the community cache. The settings icons are [Lucide](https://lucide.dev) icons (ISC),
as X-Posed uses them. Forked from
[xposed-newx-patches](https://github.com/Sylonin/xposed-newx-patches) by Sylonin (GPLv3), which
supplies the NewX hooks. Ported from
[xposed-patches](https://github.com/AetherMagee/xposed-patches) by AetherMagee (GPLv3), which
supplies the extension and the patch structure. Project setup and release tooling come from the
[Morphe patches template](https://github.com/MorpheApp/morphe-patches-template). Follows the
approach of [piko](https://github.com/crimera/piko) for NewX. This project is not affiliated
with X-Posed, X Corp. or Morphe. Details are in [NOTICE](NOTICE).

## License

GPLv3, see [LICENSE](LICENSE) and [NOTICE](NOTICE).
