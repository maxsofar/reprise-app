#!/bin/zsh
# Renders every size the apps need into assets/icon/out/.
cd "$(dirname "$0")"
B=/Applications/Blender.app/Contents/MacOS/Blender
$B -b -P make_icon.py -- out/ipad-1024.png solid 2.4 1024 1024 1.4 
$B -b -P make_icon.py -- out/mac-1024.png transparent 2.5 1024
$B -b -P make_icon.py -- out/tv-foreground-432.png transparent 2.6 432
$B -b -P make_icon.py -- out/tv-banner-1280x720.png solid 5.1 1280 720
echo done
