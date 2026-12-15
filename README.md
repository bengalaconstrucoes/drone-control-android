# Drone Control (Android)

App Android nativo para controlar o drone HfunPro (HuiYuan) para mapeamento/ortofoto.

## Build

O build e feito via GitHub Actions. O APK fica nos artifacts do workflow `build.yml`.

## Uso

1. Conecte o celular ao WiFi do drone (192.168.100.x).
2. Abra o app.
3. Toque "Conectar".
4. Desenhe a area no mapa (toque para adicionar pontos).
5. Toque "Fechar" para fechar o poligono.
6. Toque "Auto" para preencher valores recomendados (100m, 75%, 5m/s, 1080p).
7. Toque "Missao" para gerar e enviar a missao.
8. Use "Foto", "VidOn", "VidOff" para controle da camera.
9. Use "KML" para salvar a missao em KML.
10. Use "Parar" para reiniciar a conexao UDP.

## Protocolo

- UDP 19798: comandos de voo (waypoint, controle).
- TCP 4646: camera (foto, video, thumbnail).
- Waypoint: 16 bytes, formato confirmado via disassembly de libmain.so.
- Protocolo 4: pacote = [0x48, tipo, 4, 16] + body(16 bytes), sem CRC16 extra.

## Comandos

- CMD_IMG_RC_CAPTURE = 97 (foto)
- CMD_VID_RC_START = 98 (video on)
- CMD_VID_RC_STOP = 99 (video off)
- CMD_BIND_APP_UDP = 89

## Limitacoes

- Video feed (MediaCodec + H.264) implementado mas nao testado em dispositivo real.
- Gimbal (PTZ) mecanico: NAO implementado. A serializacao do FlySendInfo (17 bytes, bit-packing) e feita via JNI (getFlySendDataA9) e ainda nao foi replicada. O app original controla o gimbal via FlySendInfo.PTZ_V. Para implementar, e preciso replicar a serializacao ou capturar pacotes reais. O logging de pacotes UDP (hex dump) esta ativo para ajudar nessa engenharia reversa.
- Telemetria GPS no mapa: tenta decodificar pacotes UDP tipo 140 (0x8C) e 157 (0x9D) testando varios offsets; fallback para os primeiros 8 bytes. Hex dump de cada pacote e salvo em log para analise.
- Logging: app salva log em getExternalFilesDir/drone-control.log (pacotes UDP hex, eventos, GPS). Util para debug em campo.
- App nao testado em dispositivo real.
