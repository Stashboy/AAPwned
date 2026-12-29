# AAPwned v0.23.20

Adds **Launch on connect**, which was requested in issue #1, makes **Auto Open** work again, and fixes the end of a drive: the session now reliably closes after you turn the car off, and only the apps you used on the car screen are closed with it.

## What's new

- **Launch on connect (optional).** In AAPwned's settings, pick an app (for example Waze or Google Maps) under **Launch on connect**.
  - Each time a new car-screen session starts, your Home Launcher opens first and the chosen app opens on top of it.
  - Home and Back still take you to your launcher.
  - With **Auto Open** on, the whole thing is hands-free: plug in, and AAPwned opens with your app on top.
  - If the app is already open on the phone, it moves to the car screen, and it is closed when the car session ends, like other car-screen apps.
  - It is off (None) by default, so nothing changes unless you set it.
- **Startup guard.** If the car screen is still empty 2 seconds after a session starts, AAPwned relaunches your launcher, up to twice.

## Fixes

- **Auto Open works again.** It had been failing silently since Android Auto 17.8. AAPwned now opens on the car screen by itself once per connection. Changing the setting takes effect on the next connection, with no restart. It never pulls you back after you switch to another car app or use the X kill switch.
- **Your phone apps are no longer closed at the end of a drive.** Before, every app you opened on the phone during a drive (mail, chat, settings, even Android Auto) was force-stopped when the session ended, so some stopped sending notifications until you opened them again. Now only apps you used on the car screen inside AAPwned are closed, and apps you only used on the phone are left alone. An app you used on the car screen is closed as a whole (on the phone too), unless it is on the phone's screen when the session ends or you moved it from the car screen to the phone. Shared system parts such as Google Play services are never closed.
- **The session now ends reliably after you turn the car off.** The countdown used to freeze while the phone was locked and asleep, so sometimes it never finished, or Smart Launcher was left in the phone's recent apps. It now keeps running with the phone asleep.
  - The countdown is now shown when it starts, even if the toolbar was tucked to the screen edge or the mirror view was open.
  - After the car is off, X ends the session right away. (X during a countdown you started with X still cancels it, as before.)
  - If AAPwned's app process is killed during a drive, the countdown still starts, so the session cannot be left open.
- **Home fix.** Home sometimes did nothing. It now checks that the launcher is on the car screen, and otherwise relaunches it.
- **Renamed setting.** "Default Launch Package" is now called **Home Launcher**. It is the same setting, and your saved choice is kept.

## Install

1. Install `aapwned-0.23-18.2-r2.apk` over the existing AAPwned.
2. **Reboot once.** This release changes code that runs in Android's system process.
3. Open AAPwned. The status should read "Activated".
4. Optionally turn on **Auto Open**, pick an app under **Launch on connect**, and tap **Save**.

After this reboot, updates that only touch the app side go back to installing without one.

## Credits

The Launch on connect idea comes from the AADisplay-Beta project (koalaauto), and was requested by @Ming-zf in issue #1. The Auto Open approach (connecting from AAPwned's own process, and the car SDK keep rules) is adapted from sangas's AAPwned fork. AAPwned is a fork of **[Nitsuya/AADisplay](https://github.com/Nitsuya/AADisplay)**. All credit for the original module goes to Nitsuya. Bundled template/helper code from duzhaokun123 and QAuxiliary (cinit) is retained under their respective licenses.

versionName `0.23#18.2-r2` · versionCode `3039`
