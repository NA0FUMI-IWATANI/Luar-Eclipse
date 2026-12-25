# Luar + Eclipse v1.0.2 — input lag refinado 🌙☀️⚡

O buffer de vídeo era o maior pedaço do atraso (181 ms dos ~214 ms
estimados via Tailscale). Esta versão ataca o input lag dos dois lados
e foi testada e aprovada pelo autor em aparelho real (POCO F5 e
Moto G100): *"foi da água pro vinho"*.

## Números dos testes do autor

- **Rede local:** buffer de 24 ms, latência estimada de ~37 ms.
- **Tailscale** (um aparelho no Wi-Fi, o outro no 5G): ping de 63 ms,
  jitter de 16 ms.

Os números variam com a rede e os aparelhos — o overlay mostra os seus
ao vivo.

## O que mudou

- **Teto adaptativo do buffer de vídeo no Luar** (nova opção
  "Latência (input lag)" nas configurações da transmissão):
  - **Equilibrada** (padrão): teto de 120 ms — rede calma fica abaixo
    sozinha, jitter alto corta o excesso.
  - **Mínima**: teto de 60 ms, para o menor atraso possível; em rede
    instável pode descartar mais quadros e congelar mais.
  - Trocar o modo vale **ao reabrir o Luar** (o ajuste é lido uma vez
    por processo; a tela avisa). O restante das configurações segue
    aplicando sem desconectar.
- **Fila de envio do host mais rápida** (pacing do Eclipse esvazia a
  fila de pacotes com menos espera).
- **Ponte UDP com prioridade**: threads do relay em prioridade máxima
  e marcação DSCP no socket do túnel, nos dois apps.
- **Overlay com input lag estimado**: buffer com teto/modo aplicados e
  a conta ping + encode + fila + buffer + decode, para comparar modos
  e redes na hora.

## Downloads

- `Eclipse-host.apk` — instale no aparelho host (o que vai ser controlado)
- `Luar-controle.apk` — instale no aparelho de onde você vai jogar

Versões internas: Eclipse 1.7.8, Luar 1.8.9. Android 10+ (minSdk 29),
aparelhos ARM. APKs com assinatura de teste (debug) — o Android vai
pedir confirmação para instalar de fora da loja. Instalam por cima das
versões anteriores mantendo os dados.

## Avisos honestos

Testado pelo autor em aparelho real (POCO F5 e Moto G100), mas **sem
auditoria**. O Android exige aceitar a captura de tela uma vez por
sessão do host. Sem root, no modo toque os botões são toques sobre a
tela do host. PIN desligado só em rede de confiança. Pelo Tailscale a
latência depende da internet dos dois lados.
