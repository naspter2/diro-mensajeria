# DIRO Mensajeria

Domicilios y radio para un equipo de mensajeros.

- **Administrador:** crea mensajeros, crea y asigna domicilios, ve en el mapa dónde está cada mensajero y su cuenta.
- **Mensajero:** acepta o rechaza sus domicilios, marca cada paso hasta la entrega y ve lo que ha ganado.
- **Todos:** radio de pulsar para hablar e historial de entregas.

- `app/`: app Android (8.0 o superior).
- `server/`: servidor que reparte la voz. No guarda audios.

**Este repositorio es público.** No subas aquí la clave del equipo ni la llave de firma: la llave vive en los secretos `KEYSTORE_BASE64` y `KEYSTORE_PASSWORD` de GitHub.

## Por WiFi, sin servidor (como funciona hoy)

El celular del administrador guarda los datos y los demás se conectan a él. Todos deben estar en el mismo WiFi. No sirve en redes que aíslan a sus clientes, como muchas de invitados.

Reglas en `Dispatch.java`; conexión en `DispatchServer.java` y `DispatchClient.java`; voz en `WifiSocket.java`.

## Con servidor (pendiente)

`server/` por ahora solo reparte la voz. Para usarlo hay que poner su dirección en `default_server`.

### Servidor

1. En render.com: **New > Blueprint** y elige este repositorio.
2. Cuando pida `TEAM_KEY`, escribe la clave del equipo (mínimo 12 caracteres). 
3. Copia la dirección que te da Render, sin `https://`.

## APK

1. En GitHub: **Actions > APK**. Se compila con cada cambio en `main`; el APK queda en **Artifacts**.
2. Instálalo encima del anterior para actualizar.

También se compila en el celular con Termux: pon `diro.keystore` y `clave.txt` en una carpeta `firma/` y ejecuta `bash compilar-termux.sh`.

## Pruebas

`cd server && npm ci && npm test` y `gradle testReleaseUnitTest`. GitHub corre ambas antes de compilar el APK.
