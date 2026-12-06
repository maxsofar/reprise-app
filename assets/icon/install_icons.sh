#!/bin/zsh
# Copies the renders in assets/icon/out/ into the Mac, iPad and TV apps.
cd "$(dirname "$0")/../.."
O=assets/icon/out; R=android/app/src/main/res
sips -s format jpeg $O/ipad-1024.png --out /tmp/ipad.jpg >/dev/null   # opaque: iOS icons have no alpha
sips -s format png /tmp/ipad.jpg --out iPad/PlayerPad/Assets.xcassets/AppIcon.appiconset/icon-1024.png >/dev/null
IS=/tmp/AppIcon.iconset; rm -rf $IS; mkdir $IS
for s in 16 32 128 256 512; do
  sips -z $s $s $O/mac-1024.png --out $IS/icon_${s}x${s}.png >/dev/null
  sips -z $((s*2)) $((s*2)) $O/mac-1024.png --out $IS/icon_${s}x${s}@2x.png >/dev/null
done
iconutil -c icns $IS -o assets/icon/AppIcon.icns
cp $O/tv-foreground-432.png $R/drawable-nodpi/ic_launcher_foreground.png
cp $O/tv-banner-1280x720.png $R/drawable-nodpi/banner.png
sips -z 512 512 $O/mac-1024.png --out $R/drawable-nodpi/icon_mark.png >/dev/null
