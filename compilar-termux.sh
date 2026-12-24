#!/usr/bin/env bash
# Compila y firma el APK en el celular con Termux, sin Gradle. Uso: bash compilar-termux.sh
set -euo pipefail
cd "$(dirname "$0")"
T=build/termux
APK=DIRO-Mensajeria.apk

[ -f firma/diro.keystore ] && [ -f firma/clave.txt ] || { echo "Falta la carpeta firma con diro.keystore y clave.txt"; exit 1; }
if command -v pkg >/dev/null; then pkg install -y openjdk-21 aapt2 d8 apksigner curl zip unzip; fi

bajar() { # url destino
  [ -f "$2" ] && return
  echo "Bajando $(basename "$2")..."
  curl -fL --retry 3 -o "$2.parte" "$1"
  mv "$2.parte" "$2"
}
mkdir -p $T/lib
MAVEN=https://repo1.maven.org/maven2
bajar $MAVEN/com/squareup/okhttp3/okhttp/4.12.0/okhttp-4.12.0.jar $T/lib/okhttp.jar
bajar $MAVEN/com/squareup/okio/okio-jvm/3.6.0/okio-jvm-3.6.0.jar $T/lib/okio.jar
bajar $MAVEN/org/jetbrains/kotlin/kotlin-stdlib/1.9.10/kotlin-stdlib-1.9.10.jar $T/lib/kotlin.jar
if [ ! -f $T/android.jar ]; then
  bajar https://dl.google.com/android/repository/platform-34-ext7_r02.zip $T/plataforma.zip
  unzip -qjo $T/plataforma.zip '*/android.jar' -d $T
  rm $T/plataforma.zip
fi

de_gradle() { sed -n "s/^ *$1 = '\{0,1\}\([^']*\)'\{0,1\}$/\1/p" app/build.gradle; }
ID=$(de_gradle applicationId)
MIN=$(de_gradle minSdk)

O=$T/out
rm -rf $O
mkdir -p $O/gen $O/clases $O/dex

echo "1/4 Recursos"
sed "s/<manifest /<manifest package=\"$ID\" /" app/src/main/AndroidManifest.xml > $O/AndroidManifest.xml
aapt2 compile --dir app/src/main/res -o $O/res.zip
aapt2 link -I $T/android.jar --manifest $O/AndroidManifest.xml --java $O/gen \
  --min-sdk-version "$MIN" --target-sdk-version "$(de_gradle targetSdk)" \
  --version-code "$(de_gradle versionCode)" --version-name "$(de_gradle versionName)" \
  -A app/src/main/assets -o $O/app.apk $O/res.zip

echo "2/4 Java"
find app/src/main/java $O/gen -name '*.java' > $O/fuentes.txt
javac --release 8 -Xlint:-options -encoding UTF-8 -cp "$T/android.jar:$T/lib/*" -d $O/clases @$O/fuentes.txt
jar cf $O/clases.jar -C $O/clases .

echo "3/4 Código de Android (es lo que más tarda)"
d8 --release --min-api "$MIN" --lib $T/android.jar --output $O/dex $O/clases.jar $T/lib/*.jar
zip -qj $O/app.apk $O/dex/*.dex

echo "4/4 Firma"
apksigner sign --ks firma/diro.keystore --ks-key-alias diro --ks-pass file:firma/clave.txt --out $APK $O/app.apk
apksigner verify $APK

if [ -d ~/storage/downloads ]; then
  cp $APK ~/storage/downloads/
  echo "LISTO: abre Descargas y toca $APK"
else
  echo "LISTO: $PWD/$APK (ejecuta termux-setup-storage y repite para copiarlo a Descargas)"
fi
