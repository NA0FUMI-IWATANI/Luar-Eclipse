# Luar + Eclipse v1.0.1 — Tailscale funcionando de fora de casa 🌙☀️🌐

Correção da conexão via **Tailscale**: agora dá para jogar de fora de
casa, com o host em outra rede. Testado pelo autor em aparelho real —
conexão estabelecida pelo IP 100.x, vídeo a 5,4 Mbps e ping de 50 ms.

## O que foi corrigido

Na v1.0.0 a sinalização pelo Tailscale funcionava (pareava e trocava
oferta/resposta), mas o vídeo nunca saía: a enumeração de redes do
WebRTC não enxergava o túnel (TUN) do Tailscale em alguns aparelhos,
então nenhum candidato ICE do endereço 100.x era anunciado e a conexão
ficava travada em "checking".

- Candidato da TUN coletado (enumeração de todas as redes, sem o filtro
  que escondia a VPN sem exit node).
- **Ponte UDP própria** presa à rede VPN (`bindNetwork`) quando o
  aparelho não expõe a TUN ao WebRTC: o app anuncia o endereço 100.x e
  faz a ponte entre o túnel e o ICE local — vídeo, som e comandos
  passam sem o WebRTC perceber.
- **Anúncio garantido** dos candidatos, com re-anúncio enquanto a
  conexão não fecha e diagnóstico detalhado nos dois apps (versões,
  candidatos por tipo, estado da ponte).

## Downloads

- `Eclipse-host.apk` — instale no aparelho host (o que vai ser controlado)
- `Luar-controle.apk` — instale no aparelho de onde você vai jogar

Versões internas: Eclipse 1.7.7, Luar 1.8.8. Android 10+ (minSdk 29),
aparelhos ARM. APKs com assinatura de teste (debug) — o Android vai
pedir confirmação para instalar de fora da loja. Instalam por cima da
v1.0.0 mantendo os dados.

## Como usar de fora de casa

Tailscale ligado nos dois aparelhos, na mesma conta. No Eclipse,
confira o IP 🌐 100.x na tela inicial; digite esse IP no campo manual
do Luar uma vez — depois ele conecta sozinho ao abrir. Confira no app
do Tailscale se Eclipse/Luar não estão excluídos da VPN.

## Avisos honestos

Testado pelo autor em aparelho real (POCO F5), mas **sem auditoria**.
O Android exige aceitar a captura de tela uma vez por sessão do host.
Sem root, no modo toque os botões são toques sobre a tela do host.
PIN desligado só em rede de confiança. Pelo Tailscale a latência
depende da internet dos dois lados.
