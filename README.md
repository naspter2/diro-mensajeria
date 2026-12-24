# DIRO Mensajeria

Pulsar para hablar por canales: habla una persona a la vez y el resto del canal la oye, también con la pantalla apagada.

- `app/`: app Android (8.0 o superior).
- `server/`: servidor que reparte la voz. No guarda audios.

**Este repositorio es público.** No subas aquí la clave del equipo ni la llave de firma: la llave vive en los secretos `KEYSTORE_BASE64` y `KEYSTORE_PASSWORD` de GitHub.

## Sin servidor

Con la dirección del servidor vacía, los celulares del mismo WiFi se hablan directo, cifrado con la clave del equipo. No sirve en redes que aíslan a sus clientes, como muchas de invitados.

## 1. Servidor (una sola vez)

1. En render.com: **New > Blueprint** y elige este repositorio.
2. Cuando pida `TEAM_KEY`, escribe la clave del equipo (mínimo 12 caracteres). Es la que cada persona pondrá en la app.
3. Copia la dirección que te da Render, sin `https://`.

## 2. APK

1. Opcional: pon esa dirección en `default_server`, dentro de `app/src/main/res/values/values.xml`, para que nadie tenga que escribirla.
2. En GitHub: **Actions > APK**. Se compila con cada cambio en `main`; el APK queda en **Artifacts**.
3. Instálalo encima del anterior para actualizar.

También se compila en el celular con Termux: pon `diro.keystore` y `clave.txt` en una carpeta `firma/` y ejecuta `bash compilar-termux.sh`.

## 3. En cada celular

Nombre, canal, clave y dirección. Acepta los permisos de micrófono, notificaciones y batería: sin el de batería, algunos celulares cierran la app al apagar la pantalla.

## Pruebas

`cd server && npm ci && npm test` y `gradle testReleaseUnitTest`. GitHub corre ambas antes de compilar el APK.
