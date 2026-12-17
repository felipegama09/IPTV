#!/bin/bash
# Uso: bash ci/run-tests.sh <variante>   (ex.: tvPlay, mobilePlay)
# Instala o app e os testes no emulador, roda e guarda o relatório e as capturas de tela.
set -x
V="$1"
D=$(echo "$V" | sed -E 's/([A-Z])/-\L\1/g')   # tvPlay -> tv-play
mkdir -p out/shots
adb wait-for-device
adb shell settings put global window_animation_scale 0.5
adb install -r -g "app/build/outputs/apk/$V/debug/app-$D-debug.apk"
adb install -r -g "app/build/outputs/apk/androidTest/$V/debug/app-$D-debug-androidTest.apk"
adb logcat -c
adb shell am instrument -w -r br.gamaflix.test/androidx.test.runner.AndroidJUnitRunner > out/test.log 2>&1
adb logcat -d -v time > out/logcat.txt 2>&1
# Capturas ficam na pasta interna do app (APK de teste é "debug": run-as consegue ler).
adb exec-out run-as br.gamaflix tar c files/shots > out/shots.tar || true
(cd out && tar xf shots.tar && mv files/shots shots && rm -rf files shots.tar) || true
ls -la out/shots || true
cat out/test.log
if grep -q "OK (" out/test.log && ! grep -q "FAILURES\|Process crashed\|INSTRUMENTATION_FAILED" out/test.log; then
  echo "TESTES OK" > out/status.txt
  exit 0
fi
echo "TESTES FALHARAM" > out/status.txt
exit 1
