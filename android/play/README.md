# Putting Knightly on Google Play

## The file to upload

```sh
export JAVA_HOME=/opt/homebrew/opt/openjdk@17
./gradlew :app:bundleRelease -Pluna.playBundle     # app/build/outputs/bundle/release/app-release.aab
```

The statistics need `app/google-services.json` from the Firebase console (Project settings → Your apps). It is not in git; without it the build only warns, and the app counts nothing.

Raise `versionCode` in `app/build.gradle.kts` for every upload, and push the tag `v<versionName>` first: the app's links to its source and privacy policy point at that tag.

What this build does differently (`Store.kt`, `app/src/play/AndroidManifest.xml`):

- No access to all files, so Luna's downloaded model is deleted together with the app.
- No question about battery use, so Android may look for new games later than every hour.
- "Share Knightly" sends the link to Google Play instead of the APK.

It is signed with the upload key, `~/.android/knightly-upload.keystore`; its password is in `local.properties` (`luna.upload.*`). **Back up both, outside this computer.** Google signs what people install with a key of its own, so the APK from Telegram and the app from Google Play cannot update each other: testers delete the old one first, and lose the games stored in it.

## Order

1. **Account.** A personal account made after 13 November 2023 must first run a closed test with at least 12 testers for 14 days in a row ([Google's rule](https://support.google.com/googleplay/android-developer/answer/14151465)). Then Google looks at the application, usually within 7 days. An older account or an organisation's account can go straight to Production.
2. **Create the app** with the values in [listing.md](listing.md). The package name `app.luna.chess` can never be changed after the first upload.
3. **Internal testing:** upload the bundle, add testers by email and send them the link. Up to 100 testers, normally without a wait.
4. **Forms:** fill in App content with the answers below.
5. **Closed testing:** promote the same release and invite at least 12 people, better 20, because the 14 days need 12 who stay. Ask them for feedback; the application asks what you learned.
6. **Production:** apply on the Dashboard, then release.

## Answers for App content

| Form | Answer |
| --- | --- |
| Privacy policy | `https://github.com/EncHawk/luna/blob/v0.9.4/android/PRIVACY.md` (after the tag is pushed; use the newest tag with later versions) |
| App access | Everything works without signing in |
| Ads | None |
| Advertising ID | Not used: the manifest removes the permission that Firebase adds |
| Target audience | 13 and older |
| Content rating | No violence, sex, gambling, drugs or bad language. Users cannot talk to each other. It has an AI chat about chess, with a way to report answers. |
| Government, financial, health | No |
| Foreground service, data sync | **Network transfer: upload or download.** "The player taps Download to get Luna's 5.3 GB model for use without internet. If it is delayed, Luna does not work offline yet. If it is interrupted, the download continues from where it stopped." Google also wants a link to a video: Settings → Luna model → Download → the progress notification. |

### Data safety

Collects data: **yes**. Shares data: **no**. Encrypted in transit: **yes**. Accounts: **none**.

| Type | What it is | Answers |
| --- | --- | --- |
| Messages: other in-app messages | Questions to Luna; answers the player reports | Collected, optional, app functionality. Not only processed for a moment, because reports are kept. |
| App activity: other user-generated content | Chess positions, kept with the engine's result until 7 days without use | Collected, required, app functionality |
| Personal info: user IDs | The Lichess or Chess.com username, sent to that site | Collected, optional, app functionality |
| App activity: app interactions | Firebase Analytics: opens, sessions, time in the app | Collected, required, analytics |
| Location: approximate location | Firebase Analytics works it out from a shortened internet address | Collected, required, analytics |
| Device or other IDs | Firebase's random number for the installation | Collected, required, analytics |

The last three follow [Google's list for Analytics](https://support.google.com/analytics/answer/11582702). They hold as long as Google signals, Google Ads links and data sharing stay off in Analytics.

These follow [PRIVACY.md](../PRIVACY.md). Change both together.

## Before everybody can install it

- **The cloud can cost money.** The cloud's token can be read out of the app, and `max_containers` limits only how much runs at once. Set a workspace budget in Modal's settings before Production.
- **Read the reports** ([cloud/README.md](../cloud/README.md)).
- **Pictures:** `./gradlew :app:testDebugUnitTest --tests '*TourRecorder' -Pluna.storePictures` makes new ones in `app/build/store-pictures` with a real answer from Luna. Read that answer before using it: the check next to it covers only the moves.
