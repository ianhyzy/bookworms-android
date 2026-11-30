# Bookworms for Android TV

Bookworms for Android TV is a beautiful app that helps make e-reading more social IRL.

![Bookworms on a TV, showing the example profile's shelf of recently read books](docs/screenshots/example-profile.jpg)

Bookworms displays your digital library and reading activity on the big screen. In lieu of a bookshelf guests can snoop the spines of, they can look at your TV when it's not in use.

Bookworms also supports comparing your reading activity and history with a user you follow on Hardcover, so you can compare each other's top rated reads, book reviews, and ~~argue~~ talk about your reading tastes.

To install on your TV, [join the Google group](https://groups.google.com/g/bookworms-beta), then [opt in to the test](https://play.google.com/apps/testing/gay.ian.bookworms) and install Bookworms from Google Play, using the same Google account as your TV. Google only lets a new developer's app into the Play Store after 12 testers have been in its test for 14 days, so every tester helps.

You can also grab the `.apk` from the [latest release](https://github.com/ianhyzy/bookworms-android/releases/latest) and sideload it with `adb`. The Play and GitHub copies can't update each other, so pick one. The easiest way to sideload is to paste this prompt into an AI agent like Claude Code and let it walk you through setup:

<details>
<summary>Install prompt</summary>

```text
Help me install Bookworms, an Android TV app, on my Android TV or Google TV from this computer with adb. Before each step I must do at the TV, tell me what to press and wait for me.

1. Check that `adb version` works. If it doesn't, install Android SDK Platform Tools (https://developer.android.com/tools/releases/platform-tools, or my package manager).
2. Have me turn on Developer options: on Google TV, Settings > System > About, then press Select on "Android TV OS build" seven times. On other TVs, press the Build entry under About seven times.
3. Have me open Developer options (under Settings > System, or Device Preferences) and connect:
   - Android TV 13 or later: turn on Wireless debugging, open it, choose "Pair device with pairing code", and read you the IP address, port, and code. Run `adb pair IP:PORT`, enter the code, then run `adb connect` with the IP address and port shown on the Wireless debugging screen, which differs from the pairing port.
   - Older versions: turn on USB debugging (and Network debugging if listed), find the TV's IP address in its network settings, and run `adb connect IP:5555`. If that's refused, connect a USB cable, run `adb tcpip 5555`, unplug it, and connect again.
   Have me accept the debugging prompt on the TV, then check that `adb devices` lists it as "device".
4. Download the newest .apk from https://github.com/ianhyzy/bookworms-android/releases/latest and run `adb install -r` with it. If that fails because Bookworms from Google Play is already installed, stop and ask me; never uninstall it yourself, because uninstalling deletes its saved data.
5. Tell me Bookworms is now in the TV's apps. Ask whether I want it as the screensaver; if the TV's screensaver settings don't list it, run `adb shell settings put secure screensaver_components gay.ian.bookworms/.ui.BookwormsDream`. Then offer to turn debugging off.
```

</details>

Currently, Bookworms can pull data from Hardcover.

Goodreads and StoryGraph prefer to hoard your reading data to themselves. However, you can [import data from those apps to Hardcover](https://hardcover.app/pages/faq).

Bookworms has views for:

* Your most recent reads
* Recent updates from users on Hardcover
* "Side-by-side" comparison of your book library with another user
* Written review comparison of your Hardcover reviews with another user's

Bookworms also has an OLED-aware **Ambient mode** that dims the screen and cycles through selected views on a schedule you choose. It can also be your TV's screensaver.
