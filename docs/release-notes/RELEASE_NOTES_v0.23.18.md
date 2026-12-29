# AAPwned v0.23.18

Android Auto **18.1** compatibility fix. AA 18.1 (a major update) changed internal class signatures
that broke AAPwned's Android Auto integration — most visibly, Android Auto got **stuck in the
multitasking/dashboard layout** on every screen, with the three layout modes (multitasking /
single-app / fullscreen) no longer switchable. The facet-bar Home button and the DPI hook were also
affected. This release restores them.

## What changed

- **Restored the 3 Android Auto layout modes.** AA 18.1 inserted a new field into its internal
  `LayoutInfo` constructor, shifting another parameter by one position. AAPwned's layout hook matched
  that constructor by an exact parameter shape, so it stopped matching and threw — which cascaded and
  disabled the whole Android Auto integration (hence the stuck-multitasking layout). The matcher now
  keys off only the stable leading parameters, so it survives the shift (and future ones), and the
  layout hook applies again.
- **Hardened the hook dispatcher.** Each Android Auto hook now loads and installs independently
  (wrapped in its own try/catch). A single offset drift from a future AA update now disables only
  that one feature instead of taking down the entire module — which is what amplified this regression
  into a full outage.
- **Fixed the DPI hook's constructor match.** AA 18.1 appended an object parameter to the
  `DisplayParams` constructor, so the old "last parameter is an int" check started matching the wrong
  (synthetic) constructor. It now targets the real constructor.

## Install

Updates the existing AAPwned package in place (`aapwned-0.23-18.1-r1.apk`). Reboot after installing so
the updated Android Auto hooks load, then reconnect your head unit.

## Credits

AAPwned is a fork of **[Nitsuya/AADisplay](https://github.com/Nitsuya/AADisplay)** — all credit for
the original module goes to Nitsuya. Credit is kept here in the repo and README, never in the
installed package listing. Bundled template/helper code from duzhaokun123 and QAuxiliary (cinit) is
retained under their respective licenses.

versionName `0.23#18.1-r1` · versionCode `3037`
