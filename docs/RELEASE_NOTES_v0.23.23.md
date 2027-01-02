# AAPwned v0.23.23

Fixes for **Android 17 / One UI 9** and a reworked floating controller.

## Fixed

- **Crash on Android 17 / One UI 9.** Opening AAPwned while the car screen was active could take down the Android system service (a soft reboot). AAPwned's task listener now implements a method the newer Android added, so it no longer throws. No behavior change beyond not crashing.
- **Car screen sleeping with the phone (issue #3).** On Android 17 / One UI 9 the mirror display was being grouped with the phone's own screen, so it went black and stopped responding to touch whenever the phone screen turned off. The mirror display is now kept on and interactive on its own, so the car screen stays up and touchable while the phone sleeps — and the phone still sleeps normally. (Approach ported, with thanks, from the AADisplay-Beta project.)
- **App Library search.** In the built-in launcher, search results now update live while the on-screen keyboard is open, instead of appearing only after you hide it. The top match also stays in view.

## Changed

- **Floating controller (the edge handle).** Reworked to behave like a native edge panel: it sits as a slim handle tucked flush to the screen edge, you **drag it inward to open** the toolbar (no tap needed), and **drag it to either edge to tuck** it away. The open toolbar can still be moved anywhere. The handle is easier to grab, reliably reappears between sessions, and now follows the app's black-and-white theme (previously the default purple).

## Install

1. Install `aapwned-0.23-18.2-r12.apk` over the existing AAPwned.
2. **Reboot your phone.** This release changes code in the Android system service (the crash fix, the sleep fix, and the floating controller), so a one-time reboot is needed for it to take effect. The status screen shows "Need Reboot" until you do.
3. Connect to Android Auto.

## Credits

AAPwned is a fork of **[Nitsuya/AADisplay](https://github.com/Nitsuya/AADisplay)**. All credit for the original module goes to Nitsuya. The car-screen sleep fix is ported from **[nickcatslin/AADisplay-Beta](https://github.com/nickcatslin/AADisplay-Beta)** (GPL-3.0). Bundled template/helper code from duzhaokun123 and QAuxiliary (cinit) is retained under their respective licenses.

versionName `0.23#18.2-r12` · versionCode `3049`
