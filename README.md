# Luar + Eclipse 🌙☀️

**Moonlight + Sunshine de celular para celular.** Dois apps Android irmãos:
o **Eclipse** é o host (o "Sunshine do celular" — transmite a tela e recebe
os comandos) e o **Luar** é o controle (o "Moonlight" — recebe o vídeo e
joga). Sem PC, sem root, sem conta e sem servidor de ninguém: na mesma
Wi-Fi funciona até sem internet, e de fora de casa funciona via Tailscale.

> **Estado atual:** v1.0.2, testada pelo autor em aparelho real (POCO F5
> e Moto G100), inclusive de fora de casa via Tailscale, com o
> refinamento de input lag desta versão. Assinatura de teste (debug),
> **sem auditoria**. Android 10+ (minSdk 29), aparelhos ARM (arm64-v8a e
> armeabi-v7a).

## Prévia

![Prévia do Luar + Eclipse: boas-vindas, Eclipse com botão gigante e biblioteca de jogos](docs/previa.svg)

*Boas-vindas com o mascote, tela do Eclipse com o botão de transmissão em
destaque e a biblioteca de jogos no Luar. Imagem em `docs/previa.svg`
(PNG incorporado).*

## Recursos

- **Vídeo WebRTC** (H.264 por hardware, até 60 fps), bitrate adaptativo
  com opção de até **15 Mbps**, resolução 960p/1600p/2400p e fps 30/60
  ajustáveis durante a transmissão, sem desconectar.
- **Som da transmissão**: áudio interno do host chegando ao Luar, com
  liga/desliga e volume.
- **Atalhos de jogos estilo Sunshine**: cadastre apps/jogos no Eclipse e
  abra direto pela grade estilo Moonlight no Luar.
- **Descoberta automática** do host na rede local (mDNS + varredura da
  faixa local como plano B), IP manual e **Tailscale** (100.x) para jogar
  de fora de casa. **Cabo USB** (tethering) também é detectado.
- **PIN opcional** de pareamento, **iniciar com o sistema** no Eclipse,
  **reconexão automática** e **auto-conectar ao abrir** o Luar.
- **Proporção original sempre**: paisagem com a tela preenchida sem
  deformar, retrato sem esticar, rotação acompanhada no meio da sessão.
- **Gamepad virtual completo** e configurável (perfis, tamanho,
  transparência, grupos, vibração), que pode ser ocultado para mexer só
  com touch. Gamepad físico Bluetooth/USB no Luar também funciona.
- **Gamepad de verdade (opcional)**: modo **Bluetooth HID** (o Luar vira
  um controle Bluetooth para o host) e modo **Shizuku** (o Eclipse injeta
  eventos de gamepad de verdade via shell/ADB, sem root). Sem nenhum dos
  dois, os botões viram toques sobre os botões do jogo (modo toque).
- **Input lag refinado (v1.0.2)**: teto adaptativo do buffer de vídeo no
  Luar — modo **Equilibrada** (padrão, teto de 120 ms) ou **Mínima**
  (teto de 60 ms) nas configurações da transmissão; trocar o modo vale
  ao reabrir o Luar. Fila de envio do host mais rápida e ponte UDP com
  prioridade. Nos testes do autor: rede local com buffer de 24 ms e
  latência estimada de ~37 ms; via Tailscale, com um aparelho no Wi-Fi
  e o outro no 5G, ping de 63 ms e jitter de 16 ms.
- **Overlay de estatísticas** (fps, Mbps, buffer, input lag estimado)
  com canto, tamanho e opacidade à escolha; diagnósticos visíveis nos
  dois apps.
- **Tema gamer** escuro com neon verde BESTZONE (padrão), tema claro
  verde com branco e seguir o sistema.

## Como usar

1. Instale o **Eclipse** no aparelho que vai ser controlado (host) e o
   **Luar** no aparelho de onde você vai jogar (controle), na mesma
   Wi-Fi (5 GHz de preferência).
2. No Eclipse, ative o serviço de acessibilidade "Eclipse — controle
   remoto" (é ele que injeta os toques), cadastre os atalhos dos jogos
   se quiser e toque em **▶ Iniciar transmissão**. Aceite a captura de
   tela quando o Android pedir.
3. No Luar, toque no host encontrado (ou digite o IP), informe o PIN se
   ele estiver exigido e escolha um jogo na grade — ou "Tela inicial"
   para só transmitir.
4. No jogo, use o gamepad virtual (menu ⋮ → Editar controle para
   posicionar os botões sobre os botões do jogo), oculte os botões para
   touch puro, ou ligue um dos modos de gamepad de verdade.
5. De fora de casa: Tailscale ligado nos dois aparelhos na mesma conta;
   digite o IP 100.x do Eclipse no Luar uma vez — depois ele conecta
   sozinho ao abrir.

## Limites honestos

- **Aceite da captura**: o Android exige o consentimento do usuário para
  capturar a tela. Aceita uma vez, a sessão fica viva entre reconexões;
  novo aceite só ao parar a transmissão ou reiniciar o aparelho. Nem
  Shizuku consegue aprovar isso por você.
- **Sem root** não existe gamepad virtual de sistema: no modo toque, os
  botões são toques injetados sobre a tela do host (posicione-os sobre
  os botões do jogo). Gamepad de verdade só pelos modos opcionais
  Bluetooth HID (perto, ~10 m) ou Shizuku (reativar após reiniciar).
- Um cliente por vez; apps protegidos (banco/DRM) podem aparecer pretos;
  alguns apps bloqueiam a captura do próprio som.
- Latência realista em Wi-Fi 5 GHz: dezenas de ms; depende da rede. O
  modo de latência Mínima pode descartar mais quadros/congelar mais em
  rede instável — por isso o padrão é o Equilibrada.
- APKs com **assinatura de teste**, sem auditoria de segurança. O PIN
  desligado deixa qualquer aparelho da rede conectar — use só em rede
  de confiança.

## Compilar

Projeto Gradle com dois módulos (`eclipse/` e `luar/`), Java 17,
compileSdk 36. Com o Android SDK instalado:

```bash
./gradlew :eclipse:assembleDebug :luar:assembleDebug
```

As dependências vêm do Google Maven e do Maven Central. Os arquivos
binários de arte (ícones e mascote em PNG) não estão neste snapshot de
texto; os scripts em `tools/` geram os ícones e a prévia.

## Arquitetura

Decisões, protocolo de sinalização, limites e o histórico de correções
a partir de testes em aparelho real estão em
[`arquitetura.md`](arquitetura.md).

## Créditos e licença

- [WebRTC SDK para Android](https://github.com/webrtc-sdk/android)
  (`io.github.webrtc-sdk:android`), licença BSD-3.
- [Shizuku](https://github.com/RikkaApps/Shizuku) (API/provider),
  licença Apache-2.0. O app Shizuku em si é separado, instalado e
  ativado pelo usuário; não é embutido aqui.
- Mascote: arte do autor do projeto.

Este projeto é licenciado sob a **GPL-3.0** — veja [`LICENSE`](LICENSE).
