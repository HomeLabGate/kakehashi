# Kakehashi launcher icon

The native icon uses the owner-approved **Kakehashi bridge** from the Nagisumi Ink family.
Source: [Nagisumi Ink asset, commit b1825d4](https://github.com/HomeLabGate/Nagisumi/blob/b1825d4e0255104ebddaeb095054815beed82b15/packs/icons/src/main/res/drawable-xxxhdpi/ink_kakehashi.png)
(SHA-256 `c893181987463c1cc063d24089e9541812853dce7395948ed58eb7457e0a4913`).

The original PNG includes a dark tile. This adaptation separates the warm ivory brush coverage
from that tile, keeps the bridge's cutouts, and centers the same silhouette in a 108 dp Android
adaptive layer. The monochrome layer is white with the identical alpha mask. Android chooses
the round or other launcher mask; the icon supplies neither a baked mask nor a badge. The
launcher/pack has its previous Kakehashi mapping and does not need an update to use the native
icon in System mode.

The 192px source was converted to its brush-coverage mask using luminance, dropping levels up
to 4/255 on the black tile. The 123×45 brush region was scaled to 248×91 on the 432px layer;
all visible pixels stay within the central 33 dp radius. Android 8 (the app minimum) supports
adaptive foreground/background, and Android 13+ can use its dedicated themed layer.

Only the icon resources and their manifest references change. The app label, application ID,
minimum SDK, app behavior, versioning and signing are unchanged. A native install/update must
use the existing signing certificate for that application ID; changing the icon does not require
uninstalling or erasing app data.

Reference: [Android adaptive icon layers and safe area](https://developer.android.com/develop/ui/compose/system/icon_design_adaptive).
