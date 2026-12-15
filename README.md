# Drone Control (Android)

App focado em drones da HuiYuan que usam o mesmo protocolo. Foi feito em base no app HFun PRO e nos logs do Genai S-X1.

App Android nativo para controlar o drone HfunPro (HuiYuan) para mapeamento/ortofoto.

## Build

O build e feito via GitHub Actions (`.github/workflows/build.yml`).
- Push em `main`: gera o artifact `drone-control-apk`.
- Push de tag `v*` (ex.: `v1.5.0`): tambem publica o APK na release da tag.
- APK: `drone-control.apk` (debug).

## Uso

1. Conecte o celular ao WiFi do drone (rede 192.168.100.x). O app mostra "WiFi drone OK" no topo.
2. Abra o app.
3. Toque "Conectar".
4. Desenhe a area no mapa (toque para adicionar pontos).
5. Toque "Fechar" para fechar o poligono.
6. Toque "Auto" para preencher valores recomendados (100m, 75%, 5m/s, 1080p).
7. Toque "Missao" para gerar a rota. O app mostra a rota no mapa e o resumo (fotos, distancia, tempo, GSD).
8. Confirme "Enviar" para mandar os pontos ao drone.
9. Use "Foto", "VidOn", "VidOff" para controle da camera.
10. Use "KML" para salvar a missao em KML.
11. "Desfazer" remove o ultimo ponto. "Centrar" centraliza no drone (GPS) ou na area.
12. "Parar" fecha a conexao UDP (tambem interrompe um envio em andamento). "Limpar" apaga a area.

## Protocolo

- UDP 19798: comandos de voo (waypoint, controle). App escuta na porta 9961.
- TCP 4646: camera (foto, video).
- Cabecalho do frame: `[0x48, tipo, 4, tamanho]` + corpo (sem CRC16 extra).
- Waypoint: 16 bytes, formato confirmado via disassembly de libmain.so.
- Telemetria (drone -> app): magic `0x58`, tipo em `data[1]`, tamanho em `data[2]`, corpo a partir de `data[3]`.
  - Tipo 140 (`0x8C`) e 157 (`0x9D`): GPS. Lat em `data[3..6]` e lon em `data[7..10]` (int32 LE, x1e7).

## Comandos

- `CMD_IMG_RC_CAPTURE = 97` (foto)
- `CMD_VID_RC_START = 98` (video on)
- `CMD_VID_RC_STOP = 99` (video off)
- `CMD_BIND_APP_UDP = 89` (registra o app para receber telemetria)

## Estado do GPS

- O log salvo em `Android/data/com.hy.dronecontrol/files/drone-control.log` guarda os primeiros pacotes de cada tipo (hex) e os eventos.
- Sem fix de GPS, o drone envia lat/lon zero e o app mostra "GPS drone: sem fix".
- A validacao de campo (lat/lon corretos com fotos e log) ainda depende de voo real.

## Limitacoes

- Gimbal (PTZ) mecanico: NAO implementado. A serializacao do FlySendInfo (17 bytes, bit-packing, `getFlySendDataA9` via JNI) ainda nao foi replicada. E preciso capturar pacotes do app original ou terminar o disassembly.
- Video feed (TCP 4646 + MediaCodec H.264/H.265): implementado, nao testado em voo real. Se o stream nao abrir, o app registra o erro no log sem travar.
- App ainda nao testado em voo real (so testes de rede e de log).
