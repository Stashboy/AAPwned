# AAPwned v0.23.22

Adds a **built-in AAPwned car launcher** and a single **Display DPI** setting, plus a more honest Save.

## What's new

- **Built-in AAPwned Launcher.** AAPwned now ships its own car home screen, selected by default, so the car screen works out of the box with no second launcher to install:
  - **Home** — a drag-and-drop grid. It starts with a few common apps so it's never a blank screen; long-press to move an app, drag it to the top bar to remove, tap to open. Your car layout is saved separately from your phone's home screen.
  - **App Library** — swipe up from the bottom for every app, with a search box (type a few letters, or an acronym like "gm" for Gmail). Swipe down, or press Home, to go back.
  - In **Settings → Home Launcher**, "AAPwned Launcher (built-in)" is the default. You can still pick a third-party launcher (Nova, Smart Launcher, etc.) from the dropdown.
- **Display DPI setting.** One setting under **Display DPI**:
  - **Auto (default)** — unchanged from before; nothing to do.
  - **Custom** — one number from 100 to 400, applied on the next connection. A higher value makes the car UI larger. Note: a value above Auto can bring back YouTube's fullscreen lock.

## Changed

- **Save is honest.** If your Home Launcher choice is invalid (for example, your phone's own launcher), Save no longer silently drops your other settings — it saves everything else and tells you the launcher wasn't applied.
- **Settings tidy-up** and internal dead-code cleanup.

## Install

1. Install `aapwned-0.23-18.2-r4.apk` over the existing AAPwned.
2. **Reboot your phone.** This release changes code in the Android system service (the new launcher), so a one-time reboot is needed for it to take effect.
3. Connect to Android Auto. The AAPwned launcher appears on the car screen; set your Home Launcher and Display DPI in Settings if you want.

## Credits

AAPwned is a fork of **[Nitsuya/AADisplay](https://github.com/Nitsuya/AADisplay)**. All credit for the original module goes to Nitsuya. Bundled template/helper code from duzhaokun123 and QAuxiliary (cinit) is retained under their respective licenses.

versionName `0.23#18.2-r4` · versionCode `3041`
