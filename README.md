# Drone Control (Android)

App focado em drones da HuiYuan que usam o mesmo protocolo. Foi feito em base no app HFun PRO 1.5.75 e nos logs de voo reais (RawData.logbin).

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
6. Toque "Auto" para preencher valores recomendados (30 m, 75%, 5 m/s, 1080p).
7. Toque "Missao" para gerar a rota. O app mostra a rota no mapa e o resumo (fotos, distancia, tempo, GSD).
8. Confirme "Enviar" para mandar os pontos ao drone.
9. Use "Foto" (baixa via FTP e grava EXIF/geotag), "VidOn", "VidOff" para controle da camera.
10. Use "KML" para salvar a missao em KML.
11. "Desfazer" remove o ultimo ponto. "Centrar" centraliza no drone (GPS) ou na area.
12. "Parar" fecha a conexao UDP (tambem interrompe um envio em andamento). "Limpar" apaga a area.
13. "RTH" aciona o retorno ao ponto de decolagem (envia o comando A9 nativo repetido por ~1,5 s).

## Protocolo

- UDP 19798: comandos de voo (waypoint, RTH/controle). App escuta na porta 9961; se estiver ocupada, usa uma porta UDP efemera e registra o app no drone com `CMD_BIND_APP_UDP`.
- TCP 4646: camera (foto, video).
- Cabecalho do frame: `[0x48, tipo, 4, tamanho]` + corpo (sem CRC16 extra).
- Waypoint: 16 bytes, formato confirmado via disassembly de `libmain.so`:
  - `lon` int32 LE (x1e7) em `buf[3..6]`; `lat` int32 LE (x1e7) em `buf[7..10]`.
  - `packed = (hover & 0xFF) << 24 | (speed*10 & 0x7F) << 17 | (indice & 0xFFF) << 5 | (alt & 0x1F)`.
  - Limites validados: altitude **1..31 m** (5 bits), velocidade **0,1..12,7 m/s** (7 bits apos `*10`), indice **0..4095**.
  - Envio em lotes de no maximo **31 pontos** (como o `FlyControlManager` original), com pausa de 150 ms entre lotes e indice absoluto na missao (sem `idx % 31`).
- RTH: replicado do `FlySendRunnable` original. `FlySendInfo.GoHome=1` e serializado por `SDLActivity.getFlySendDataA9(info, true)` (JNI `nativeGetFlySendDataA9` da `libmain.so`), gerando 17 bytes em `info.dataA9`. O pacote UDP e o header `HandFollowPkt` (19 bytes, tipo 3) + `dataA9` = 36 bytes, reenviado a cada 10 ms por 1,5 s em thread daemon (interrompido ao fechar o link).
- Telemetria (drone -> app): magic `0x58`, tipo em `data[1]`, tamanho em `data[2]`, `total = data[2] + 4`. Checksum: `XOR(data[1..total-1]) == 0` (exclui o magic). Um datagrama pode conter varios pacotes concatenados; o app valida tamanho/checksum e ignora bytes invalidos.
  - Tipo 140 (`0x8C`): GPS. `lon` int32 LE em `data[3..6]`, `lat` int32 LE em `data[7..10]` (x1e7); `speedH = data[14]/20` m/s; `speedV = data[15]/10` m/s.
  - Tipo 157 (`0x9D`): GPS alternativo (mesmo layout de lat/lon do `0x8C`; nao aparece nos RawData atuais).
  - Tipo 139 (`0x8B`): atitude. roll/pitch/yaw int16 LE em `data[3]/[5]/[7]` (graus x100).
  - Tipo 63 (`0x3F`): bateria. `data[11]/10` = volts; `data[12] >> 3` = satelites; `data[15]` = altura (m).
  - Tipo 156 (`0x9C`): `data[15..16]` u16 LE = distancia (m); `data[19]` = altura (m).

## Camera, FTP e geotag

- "Foto" captura um snapshot da telemetria no instante do clique, envia `CMD_IMG_RC_CAPTURE` por TCP 4646 e consulta o FTP do drone (`192.168.100.1`, `/tmp/photo/` e `/mnt/photo/`) a cada 1 s por ate 15 s procurando uma foto nova (nome/horario >= clique - 2 s e diferente da ultima baixada).
- O download usa arquivo `.part`, confere o tamanho e so entao renomeia para um nome local unico (sem sobrescrever).
- O EXIF e gravado com data/hora do clique (local e GPS UTC), lat/lon, altitude, rumo, velocidade e descricao com tensao/satelites/distancia.

## Comandos

- `CMD_IMG_RC_CAPTURE = 97` (foto)
- `CMD_VID_RC_START = 98` (video on)
- `CMD_VID_RC_STOP = 99` (video off)
- `CMD_BIND_APP_UDP = 89` (registra o app para receber telemetria)

## Estado do GPS

- O log fica em `Android/data/com.hy.dronecontrol/files/`:
  - `drone-control.log`: sessao atual (uma por execucao do app).
  - `logs/session-<data>.log`: sessoes anteriores (mantem as 30 ultimas).
  - `logs/crash-<data>.txt`: stack trace + ultimas 400 linhas quando o app fecha por erro (mantem os 10 ultimos).
  - `flight-<data>.csv`: telemetria de voo a cada ~400 ms.
  - `missions/mission-<data>.json`: plano gerado (poligono, waypoints, parametros).
- Toque no botao **Logs** (ou segure o texto de status) para ver as estatisticas de rede/telemetria e as ultimas linhas. O botao **Compartilhar** gera um ZIP (`drone-logs-<data>.zip`) com o log atual, sessoes, crashes, CSVs de voo, missoes JSON/KML e `resumo.txt`, e abre o menu de compartilhamento (WhatsApp/e-mail/Drive).
- Niveis do log: `D` (debug), `I` (info), `W` (aviso) e `E` (erro), com data/hora em ms, tag e nome da thread. Rotacao em 8 MB.
- CSV de voo: `hora,lat,lon,alt,yaw,volt,sat,speedH,speedV,roll,pitch,dist` (as 7 primeiras colunas sao compativeis com as ferramentas antigas).
- Sem fix de GPS, o drone envia lat/lon zero e o app mostra "GPS drone: sem fix".
- A validacao de campo (lat/lon corretos com fotos e log) ainda depende de voo real.

## Testes

- `gradle :app:testDebugUnitTest` roda os testes JVM (`app/src/test/java/com/hy/dronecontrol/`), que travam o layout dos pacotes (CRC, frame, waypoint de 16 bytes, parse/checksum e telemetria 140/139/63/156/157) e as regras do planejador (GSD, limites de altitude/velocidade e varredura).
- O workflow roda os testes antes de gerar o APK; se algum teste falhar, o build para.

## Aviso importante

- Os resultados variam muito de acordo com o modelo do drone, bateria, ambiente e condicoes de voo. O teste mencionado e: "O radio do S-X1 e bem forte para a categoria (alcancou facilmente 1 km a 1,5 km em testes reais)". Nao ha garantia de alcance, estabilidade ou comportamento igual em outros modelos.
- Este projeto e experimental e fornecido "como esta". O autor nao se responsabiliza por uso indevido, danos ao equipamento, perda de dados, acidentes ou qualquer problema decorrente do uso do app ou do protocolo.

## Limitacoes

- Gimbal (PTZ) mecanico: NAO implementado.
- Missoes com mais de 31 pontos sao enviadas em lotes e o app avisa na tela; o comportamento do firmware ao receber varios lotes ainda nao foi confirmado em voo real. Acima de 4096 pontos o envio e recusado (limite de 12 bits do indice).
- RTH, FTP/geotag e video feed (TCP 4646 + MediaCodec H.264/H.265) foram implementados mas nao testados em voo real; o fluxo exato de cancelamento do RTH no app original nao foi totalmente mapeado.
- App ainda nao testado em voo real (so testes de rede e de log).
