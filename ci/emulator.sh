#!/bin/bash
# Temporary: tries the assistant on an emulator
P=io.github.ljlies.innerspeech
O=out; mkdir -p $O
n=0; shot() { n=$((n+1)); adb exec-out screencap -p > $O/$(printf %02d $n)-$1.png; }
tap() { # by text or description
  adb shell uiautomator dump /sdcard/u.xml >/dev/null 2>&1; adb pull /sdcard/u.xml $O/u.xml >/dev/null
  xy=$(python3 - "$1" <<'PY'
import re,sys,xml.etree.ElementTree as E
for e in E.parse('out/u.xml').iter('node'):
    if sys.argv[1] in (e.get('text'),e.get('content-desc')):
        a=list(map(int,re.findall(r'\d+',e.get('bounds')))); print((a[0]+a[2])//2,(a[1]+a[3])//2); break
PY
)
  echo "tap $1: $xy"; [ -n "$xy" ] && adb shell input tap $xy
}
adb root; sleep 5; adb wait-for-device
adb install -r -g app/build/outputs/apk/debug/app-debug.apk
P=$(adb shell pm list packages | grep -i innerspeech | sed 's/package://' | tr -d '\r' | head -1); echo "package $P"
C=io.github.ljlies.innerspeech.assist
adb shell pm enable $P/$C.AssistActivity
adb shell pm enable $P/$C.AssistService
adb shell cmd role add-role-holder android.app.role.ASSISTANT $P
sleep 4
for s in assistant voice_interaction_service voice_recognition_service assist_structure_enabled assist_screenshot_enabled; do echo "$s=$(adb shell settings get secure $s)"; done
adb shell dumpsys voiceinteraction | head -40 > $O/vis.txt
adb logcat -c
adb shell am start -W -a android.settings.SETTINGS; sleep 5; shot settings
adb shell input keyevent KEYCODE_ASSIST; sleep 1; shot assist-1s; sleep 3; shot assist-4s
adb shell input tap 540 700; sleep 1; shot tapped
adb shell input swipe 300 500 800 1000 600; sleep 1; shot circled
tap Photo; sleep 6; shot camera
adb shell dumpsys activity activities | grep -i -E 'resumed' | head
adb shell input keyevent KEYCODE_CAMERA; sleep 5; shot taken
tap Done; sleep 5; shot after-photo
tap Done; sleep 4; shot done
adb shell am start -W -n $P/io.github.ljlies.innerspeech.ui.MainActivity; sleep 5; shot app
adb shell run-as $P ls -l files/seen databases
adb shell am start -W -a android.settings.SETTINGS; sleep 2
adb shell input keyevent KEYCODE_ASSIST; sleep 4; adb shell input tap 540 700; sleep 1; shot second
tap Done; sleep 4; shot second-done
adb shell run-as $P ls -l files/seen
adb shell am start -W -n $P/io.github.ljlies.innerspeech.ui.MainActivity; sleep 4
tap Untitled; sleep 3; shot note
adb logcat -d > $O/logcat.txt
grep -E "AssistSession|AssistScreen|FATAL|AndroidRuntime|BackgroundActivity|Background activity|VoiceInteraction|Seeing" $O/logcat.txt | head -60
exit 0
