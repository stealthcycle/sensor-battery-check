# Sensor Battery (Android)

Android version of Sensor Battery Check. The screens are bundled in `app/src/main/assets/index.html`;
Bluetooth scanning (`MainActivity.java`) and battery reading (`BatteryReader.java`) are native.
The app has no internet permission.

`index.html` is made from the web app's page: change `../index.html`, then run
`python3 android/tools/make_page.py` from the repository's top folder.

Build: `SBC_KEYSTORE_PROPS=/path/to/keystore.properties gradle testReleaseUnitTest lintRelease assembleRelease`
(JDK 17+, Android SDK platform 36). Raise `versionCode` and `versionName` in `app/build.gradle` for
every release, and always sign with the same key: Android refuses an update signed with another one.

Open `index.html?demo` for simulated sensors.

The signing key is not in this repository.
