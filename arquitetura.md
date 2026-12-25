# Luar + Eclipse — arquitetura e decisões

Projeto decidido por Naofumi em 2026-12-24: uma dupla de apps Android no
estilo Moonlight + Sunshine, mas com um **celular Android como host** (o
aparelho que é controlado/jogado é um Android, não um PC).

## Os dois apps

- **Eclipse** (host, o "Sunshine do celular") — pacote `app.eclipse.host`.
  Roda no Android que será controlado. Captura a tela, transmite o vídeo e
  injeta os comandos recebidos. Pareamento por PIN de 4 dígitos.
- **Luar** (controle, o "Moonlight") — pacote `app.luar.controle`.
  Roda em outro aparelho (celular, tablet, TV box). Mostra a tela do host
  em tela cheia, com gamepad virtual, toque direto e gamepad físico.

## Tema visual (correção do usuário, 2026-12-24)

**Nada de tema noturno.** Tema padrão dos apps BESTZONE, como o Umbra XMR:
clean, verde com branco — fundo claro (`#F2F8F3`/branco), verde principal
(`#0E8A4A`/`#12A058`), texto verde-escuro (`#0D3B24`), chips verde-claros
(`#D9F2E2`). Ícones e prévia no mesmo tema.

## Tecnologia de conexão: WebRTC

- Vídeo H.264/H.265 com codificação por **hardware** (MediaCodec via
  WebRTC), canal de dados para os comandos, tudo cifrado (DTLS-SRTP).
- Biblioteca: `io.github.webrtc-sdk:android:150.7871.10` (API `org.webrtc`,
  BSD-3). O AAR antigo `org.webrtc:google-webrtc` não está mais no Maven
  Central (404 verificado em 2026-12-24); o SDK comunitário mantido é a
  rota oficial atual e traz as mesmas classes (`ScreenCapturerAndroid`,
  `SurfaceViewRenderer`, `PeerConnection`, `DataChannel`).
- **Rede local primeiro**: sem servidor externo, sem conta, sem login.
  Candidatos ICE apenas da rede local (host candidates). Fora de casa
  (sinalização pública + STUN/TURN) fica para uma próxima versão.

## Sinalização e descoberta (rede local)

- Eclipse anuncia `_eclipse._tcp` via **mDNS/NSD** (nome do aparelho).
- Sinalização em **TCP simples com JSON por linha** na porta 8790
  (equivalente prático a um WebSocket local, sem dependência extra):
  `hello` (com PIN) → `hello-ok`/`hello-denied` → `offer`/`answer`/`ice`.
  O host cria a oferta depois de validar o PIN; um cliente por vez.
- Luar descobre hosts via NSD e também aceita IP manual.

## Eclipse (host) — como funciona

- `MediaProjection` (permissão pedida a cada sessão, exigência do Android)
  + `ScreenCapturerAndroid` do WebRTC criando o `VirtualDisplay`.
- Serviço em primeiro plano tipo `mediaProjection`, com notificação e
  botão de parar. Qualidade selecionável (econômica/automática/alta),
  até 60 fps, teto de bitrate de 12 Mbps.
- Comandos chegam pelo canal de dados e são injetados pelo **serviço de
  acessibilidade** (`dispatchGesture`, traços contínuos multi-toque em
  lotes de ~20 ms). Ações globais: voltar, início, recentes, notificações;
  volume pelo `AudioManager`. **Sem root.**

## Eclipse: iniciar com o sistema (v1.0.1, pedido do usuário)

- Interruptor **"Iniciar com o sistema"** na tela inicial do Eclipse
  (salvo em preferências; o Luar não muda). Ligar o interruptor já sobe
  o Eclipse em modo de espera na hora; desligar em modo de espera para
  o serviço. A qualidade de vídeo escolhida também fica salva.
- `BootReceiver` para `BOOT_COMPLETED`, `QUICKBOOT_POWERON` e
  `MY_PACKAGE_REPLACED` (após atualizar o app): se o interruptor estiver
  ligado, sobe o `HostService` em **modo de espera** — serviço em
  primeiro plano tipo `specialUse`, anúncio mDNS, sinalização aberta,
  PIN novo na notificação persistente "Eclipse pronto — toque para
  autorizar a captura". Se o aparelho bloquear subir o serviço no boot,
  cai para uma notificação "toque para abrir".
- **Limite honesto (sem root não há caminho legítimo):** a captura de
  tela (`MediaProjection`) exige consentimento do usuário a cada sessão
  e o token não sobrevive ao reboot; no Android 14+ o token é de uso
  único (um `VirtualDisplay` por aceite). Screenshot por acessibilidade
  é lento e não serve para vídeo — não usado. Ou seja: **o boot deixa
  tudo pronto, mas o vídeo só começa após o usuário aceitar a captura**
  no host. Fluxo: Luar conecta com o PIN → Eclipse segura a conexão
  (`need-capture`, que o Luar ignora aguardando a oferta) e mostra
  notificação de alta prioridade/tela cheia "O Luar quer conectar" →
  usuário aceita a captura → serviço promove para `mediaProjection` e
  a oferta WebRTC sai na hora. Se a captura já estava autorizada,
  transmite direto. No Android 14+, ao desconectar, o token já foi
  consumido: volta ao modo de espera e o próximo acesso pede novo
  aceite. Se o sistema encerrar a captura e o início automático estiver
  ligado, volta ao modo de espera em vez de parar.
- `BOOT_COMPLETED` só chega **depois do primeiro desbloqueio** do
  aparelho. Tela inicial também pede **isenção de otimização de
  bateria** (com status) e, no Android 14+, a permissão de **alerta em
  tela cheia** quando ela não está concedida. Em Xiaomi/Redmi/POCO é
  preciso liberar também o "início automático" nas configurações do
  sistema — declarado na tela inicial.

## Luar (controle) — como funciona

- `SurfaceViewRenderer` em tela cheia landscape, escala "aspect fit";
  toques fora do gamepad viram toques diretos no host (coordenadas
  normalizadas sobre a área do vídeo, sem erro de letterbox).
- **Gamepad virtual** completo: analógicos esquerdo/direito, A/B/X/Y,
  L1/L2/R1/R2, D-pad, Start/Select. Botões móveis no modo edição,
  tamanho ajustável, transparência ajustável, multi-toque, **3 perfis**
  de layout salvos (um por jogo, por exemplo).
- Sem root não existe gamepad virtual de sistema no Android: cada botão
  vira um **toque mapeado** na posição onde ele está sobre o vídeo
  (posicione os botões sobre os botões do jogo uma vez por perfil).
  Analógicos viram arrasto a partir da base.
- **Gamepad físico** Bluetooth/USB: botões e eixos lidos e convertidos
  nos mesmos comandos.

## Limites honestos (declarados ao usuário)

- Sem root: a captura pede permissão **a cada sessão**; injeção de toque
  via acessibilidade tem um pequeno atraso; apps de banco/DRM bloqueiam a
  captura (tela preta nesses apps).
- Sem gamepad virtual de sistema: mapeamento para toques (acima).
- Latência realista: **30–80 ms** em Wi-Fi 5 GHz bom; rede congestionada
  ou 2,4 GHz piora bastante.
- **Sem áudio na v1** (captura de áudio interno exige
  `AudioPlaybackCapture` + permissão de microfone e nem todo app permite;
  fica para a próxima versão).
- Um cliente por vez; só rede local na v1; rotação do host no meio da
  sessão pode deixar barras na imagem (reiniciar a transmissão resolve).
- Versão inicial, sem auditoria; assinatura debug (teste).

## Build neste ambiente

- Toolchain reaproveitada (`~/workspace/cherry-native/toolchain`): JDK 17,
  Gradle 8.14.3 offline, AGP 8.13.2 do repositório local, SDK android-36.
- Java/Gradle não atravessa o proxy: dependências baixadas via `curl`
  para `local-maven/` (`fetch-deps.py`) e Gradle roda `--offline`.
- Sem AndroidX: só framework + WebRTC. Java 17, `minSdk 29` (Android 10+),
  `targetSdk 35`, `compileSdk 36`. ABIs: arm64-v8a e armeabi-v7a
  (o AAR também traz x86/x86_64, fora do APK para enxugar).
- `./build.sh` compila os dois e copia para `~/workspace/your_files/`
  como `Eclipse-host.apk` e `Luar-controle.apk`.

## Como testar

1. Instalar **Eclipse** no celular que será controlado e **Luar** no
   outro aparelho; os dois na **mesma rede Wi-Fi** (5 GHz de preferência).
2. No Eclipse: ativar o serviço de acessibilidade quando o app pedir
   (botão na tela inicial), tocar em **Iniciar transmissão**, aceitar a
   permissão de captura de tela e anotar o **PIN** exibido.
3. No Luar: o Eclipse deve aparecer na lista (ou digitar o IP mostrado
   no Eclipse), tocar nele, digitar o PIN.
4. A tela do host aparece em tela cheia. Toque direto funciona; o
   gamepad virtual fica por cima — use **Editar** para posicionar os
   botões sobre os botões do jogo e salve no perfil.

## Correção 2026-12-24 — crash do Luar ao conectar com PIN (Luar 1.0.1 / Eclipse 1.0.2)
- Relato: no Luar, ao digitar o PIN e conectar, o app fechava.
- Causas prováveis encontradas no código: (1) `PeerConnectionFactory.initialize()` era chamado a cada tentativa de conexão (nova StreamActivity no mesmo processo) — a inicialização nativa do WebRTC deve rodar uma vez por processo; (2) no Luar, `EglBase`/`SurfaceViewRenderer` eram criados antes de inicializar o WebRTC; (3) exceções/`Error` (ex.: falha ao carregar a lib nativa) no caminho PIN → sinalização → WebRTC não eram capturados (`catch Exception` não pega `Error`), derrubando o app sem mensagem. Mesmo padrão de initialize repetido existia no Eclipse ao parar/voltar o serviço.
- Correções: initialize uma única vez por processo (guarda estática, applicationContext) nos dois apps; no Luar, WebRTC inicializa antes de EglBase/renderer; todo o fluxo de conexão protegido com `catch Throwable` — falha vira mensagem "Não foi possível conectar: ..." com toque para voltar à lista; mensagem `need-capture` agora mostra "autorize a captura no Eclipse"; Eclipse envia `{"t":"error"}` se falhar ao iniciar o vídeo e o Luar exibe; descoberta NSD e abertura da tela protegidas; `onDestroy` tolerante a nulos; gravador de último crash no Luar (mostra "Último erro registrado" na tela inicial para diagnóstico por print).
- Versões: Luar 1.0.1 (versionCode 2), Eclipse 1.0.2 (versionCode 3), mesma chave de assinatura, instalam por cima. Não testado em aparelho real nesta correção — aguardando reteste do Naofumi.

## Correção Luar 1.0.2 (2026-12-24, crash no POCO F5)
Erro registrado pelo usuário: `NullPointerException: DecorView.getWindowInsetsController() on a null object reference` ao abrir a StreamActivity após o PIN. Causa: `hideSystemBars()` era chamado no `onCreate` antes do `setContentView`, quando o DecorView ainda é nulo nesse aparelho. Correção: modo imersivo só após `setContentView` e em `onWindowFocusChanged`, com nulo/guarda API 30+/fallback `systemUiVisibility` (Android 10) e try/catch. Blindagem extra: `getIntent()` nulo, `statusText`/`gamepad` nulos nos callbacks e na entrada física. Eclipse não tinha o padrão (sem WindowInsetsController) e não mudou.

## Luar 1.1.0 (2026-12-24) — tela "Configurar controle" 🎮
Pedido do Naofumi: configurar o gamepad virtual sem precisar conectar.
- Nova `GamepadConfigActivity`, acessível da tela inicial do Luar (cartão
  "Controle virtual" → botão "🎮 Configurar controle"). Editor em tela
  cheia landscape sobre grade neutra ("tela de exemplo"), reutilizando o
  mesmo `GamepadView` em modo edição: arrastar botões/analógicos/D-pad.
  Painéis superior/inferior escondíveis pelo botão flutuante "⚙️ Ajustes"
  (para posicionar botões de baixo sem o painel por cima). Modo imersivo
  com as mesmas proteções da correção v1.0.2 (só após `setContentView`,
  nulo/guarda API 30+/fallback Android 10/try-catch).
- Ajustes **por perfil** (3 perfis), salvos no `_cfg` do JSON de cada
  perfil em `luar-gamepad` (mesma fonte de verdade da transmissão):
  tamanho geral dos botões (slider 0,6–1,6×, além do tamanho individual
  do botão selecionado), transparência (slider, agora por perfil; a
  chave global antiga `alpha` é o fallback de migração),
  mostrar/esconder grupos (analógicos, A/B/X/Y, gatilhos L/R, D-pad,
  Start/Select — grupo escondido não desenha nem recebe toque virtual;
  gamepad físico continua funcionando), vibração ao tocar (liga/desliga,
  18 ms no pressionar) e "Restaurar padrão" por perfil (posições,
  tamanhos e ajustes; mantém o nome, com confirmação).
- Perfis podem ser **renomeados** (ex.: nome do jogo); o nome aparece no
  seletor da tela de configuração e no botão de perfil do painel de
  edição durante a transmissão. O perfil atual (`current-profile`) é
  compartilhado: trocar num lugar reflete no outro.
- Versão: Luar 1.1.0 (versionCode 4), mesma chave de assinatura (instala
  por cima da 1.0.2 mantendo dados e perfis). Eclipse não mudou.
  Verificado com `aapt2`/`apksigner`. Não testado em aparelho real nesta
  versão — aguardando teste do Naofumi.

## Eclipse 1.1.0 / Luar 1.2.0 (2026-12-24) — atalhos estilo Sunshine/Moonlight
Pedido do Naofumi: cadastrar atalhos no Eclipse (como no Sunshine) e os
jogos aparecerem no Luar (como no Moonlight) para iniciar direto.
- **Eclipse**: nova seção "Atalhos" na tela inicial (ícone + nome,
  ↑ ↓ para reordenar, ✕ para remover, até 30). "+ Adicionar atalho"
  abre seletor com busca dos apps instalados lançáveis
  (`queryIntentActivities` MAIN/LAUNCHER + bloco `<queries>` no
  manifest — sem `QUERY_ALL_PACKAGES`, sem root; exclui o próprio
  Eclipse e marca os já adicionados). Salvos em preferências
  (`Shortcuts.java`), na ordem escolhida.
- **Protocolo**: o `hello-ok` agora leva `shortcuts` (nome + pacote +
  ícone PNG 96×96 em base64 por atalho). Novo comando do Luar
  `{"t":"launch","pkg":...}`; o Eclipse só abre o que está cadastrado
  e responde `launch-ok`/`launch-error` (app desinstalado/inexistente
  vira erro amigável e o Luar volta para a grade). Com a captura
  autorizada, abre na hora (`getLaunchIntentForPackage`) e o vídeo
  mostra o jogo abrindo; em modo de espera (sem captura), guarda o
  pedido, dispara a autorização de captura e abre o jogo assim que o
  usuário aceita (`attachCapture`). Pedido pendente é limpo ao
  desconectar/parar.
- **Luar**: ao parear, se houver atalhos, mostra grade estilo
  Moonlight (4 colunas, ícones + nomes, tema BESTZONE) sobre a
  transmissão, com "🖥️ Tela inicial" como primeira opção (só
  transmitir, sem abrir nada). Tocar num jogo manda `launch` e entra
  na transmissão. Sem atalhos cadastrados, vai direto para a
  transmissão como antes. Grade protegida com catch Throwable (falha
  só fecha a grade), status guardado/restaurado atrás da grade,
  proteções de crash anteriores mantidas.
- **Limites**: abrir app exige o aparelho host desbloqueado; a
  captura continua pedindo aceite uma vez por reinicialização (e, no
  Android 14+, a cada nova sessão após desconectar); em alguns
  aparelhos o Android pode restringir abrir app a partir de segundo
  plano — manter o Eclipse liberado (bateria/início automático) ajuda.
- Versões: Eclipse 1.1.0 (versionCode 4), Luar 1.2.0 (versionCode 5),
  mesma chave de assinatura (instalam por cima). Verificado com
  `aapt2`/`apksigner`. Não testado em aparelho real nesta versão —
  aguardando teste do Naofumi.

## Eclipse 1.2.0 / Luar 1.3.0 (2026-12-24) — vídeo travado no "autorize a captura", menu ⋮ e modo touch
Teste real do Naofumi (foto, POCO F5): Luar conecta, PIN aceito, gamepad
aparece, mas tela preta em "PIN aceito! Autorize a captura…" — inclusive
depois de ele autorizar no Eclipse. Investigação do caminho pós-aceite:
- Confirmado no bytecode do SDK WebRTC: `getMediaProjection` só roda no
  `startCapture`, depois da promoção do FGS para mediaProjection — ordem
  estava certa. Os pontos frágeis eram: (1) o pedido de captura dependia
  só da notificação/tela cheia (Android 14+ exige permissão separada de
  full-screen; Xiaomi/POCO pode silenciar) e a tela inicial do Eclipse não
  mostrava que havia cliente aguardando nem botão óbvio no topo (o botão
  principal fica no fim da rolagem); (2) falhas de negociação eram
  silenciosas — `createOffer`/`setLocalDescription` no Eclipse e
  `setRemoteDescription`/`createAnswer` no Luar só iam para o log, deixando
  o Luar preso na tela preta sem erro; (3) candidatos ICE do Luar que
  chegavam antes da resposta ser aplicada eram descartados no Eclipse
  (sem fila, diferente do Luar); (4) `attachCapture` sem try/catch podia
  derrubar o serviço sem avisar o Luar; (5) o Luar não tinha como sair do
  estado need-capture senão pelo primeiro quadro.
- **Eclipse 1.2.0**: `HostService.isClientWaiting()` + cartão de alerta no
  topo da tela inicial ("📲 O Luar está aguardando!" + botão grande
  "Autorizar captura agora") sempre que há cliente aguardando; se a tela
  do Eclipse estiver aberta, o pedido de captura abre direto (uma vez por
  espera; negar não repete, botão continua). Notificação de espera reflete
  o cliente aguardando, alerta de alta prioridade com visibilidade pública
  repetido até 3× a cada 20 s, aviso na tela inicial se as notificações
  estiverem desligadas (com botão para liberar). `attachCapture` protegido
  com catch Throwable + erro enviado ao Luar; nova mensagem
  `capture-authorized` assim que o aceite chega; fila de ICE remoto até a
  resposta ser aplicada; falhas de oferta/resposta viram erro visível nos
  dois lados; linha "Diagnóstico:" na tela inicial com o último marco
  (pareado/aguardando captura/captura autorizada/oferta enviada/resposta
  aplicada/ICE/conectado).
- **Luar 1.3.0**: mensagem de espera orienta tocar em "Autorizar captura
  agora" no Eclipse (notificação ou tela inicial); trata
  `capture-authorized` e muda o status a cada marco (oferta recebida,
  resposta enviada, ICE conectado aguardando quadro); falhas de
  negociação viram mensagem na tela; diagnóstico em texto pequeno no canto
  inferior após 8 s sem vídeo (pareado/captura/oferta/resposta/ICE/
  conexão/comandos/segundos) para print. Barra superior encolheu para um
  botão **⋮** no canto superior direito — tocar abre o menu (Voltar,
  Início, Recentes, Ocultar/Mostrar botões, Editar controle, Sair); nada
  mais fica sobre o jogo. **Ocultar botões virtuais (modo touch)** no menu
  ⋮, com preferência salva (`luar-stream/pad-visible`): oculto, a tela
  inteira é toque direto; grupos da configuração continuam valendo.
- Versões: Eclipse 1.2.0 (versionCode 5), Luar 1.3.0 (versionCode 6),
  mesma chave de assinatura (instalam por cima), minSdk 29, verificados
  com `aapt2`/`apksigner`. Não testado em aparelho real nesta correção —
  aguardando reteste do Naofumi com print do diagnóstico se travar.

## ICE preso em "checking" (2026-12-24, Eclipse 1.2.1 / Luar 1.3.1)

- **Sintoma no aparelho real** (foto do Naofumi, POCO F5, Luar 1.3.0):
  sinalização completa — pareado ✓, captura autorizada ✓, oferta ✓,
  resposta ✓ — mas ICE em `checking` por 60 s+, tela preta. Igual
  entrando pela grade de atalhos ou direto: o bloqueio é o ICE, não o
  caminho de início da sessão.
- **Auditoria do código**: trickle estava correto nos dois lados
  (onIceCandidate → JSON `{"t":"ice",sdpMid,sdpMLineIndex,candidate}`,
  fila até a remote description ser aplicada, addIceCandidate depois).
  Sem servidores ICE (só candidatos host), nenhuma porta fixa.
- **Causa raiz provável**: o libwebrtc novo (SDK 150) mascara o IP
  local nos candidatos host com nome mDNS (`xxxx.local`). Resolver
  esse nome exige multicast, que o Android filtra sem MulticastLock —
  o Eclipse segurava o lock, mas a StreamActivity do Luar não (o lock
  era só da tela inicial/descoberta). Resultado: candidatos trocados,
  mas nenhum par utilizável → ICE `checking` para sempre. Não há flag
  Java no SDK para desligar o mDNS (conferido no AAR: RTCConfiguration
  não expõe; só `portAllocatorFlags` sem constante pública).
- **Correção (os dois lados)**: reescrever candidatos `.local` para o
  IP real do parceiro, conhecido pelo socket de sinalização TCP
  (Eclipse: `socket.getInetAddress()` do cliente; Luar: endereço do
  socket conectado) — determinístico na rede local e também via
  Tailscale (IP 100.x da sinalização). Luar passa a segurar
  MulticastLock durante a transmissão. Um STUN público
  (`stun.l.google.com:19302`) entra como reserva (candidato srflx)
  para redes com isolamento entre aparelhos; coleta trickle, então
  STUN lento/sem internet não trava os candidatos host.
  `iceTransportsType=ALL` e `candidateNetworkPolicy=ALL` explícitos.
- **Diagnóstico ampliado**: contadores de candidatos nos dois apps
  (env/rec/aplic + quantos `.local→IP`) na linha de diagnóstico do
  Eclipse e no texto do canto do Luar — o próximo print distingue
  troca de candidatos (zerados) de roteamento (trocou e não fecha).
- **Sem espera infinita**: se o ICE ficar >25 s sem conectar após a
  resposta (ou entrar em `failed`), o Luar pede **ICE restart** uma
  vez (mensagem `{"t":"ice-restart"}`; Eclipse reoferta com
  `IceRestart=true`, novos ufrag/candidatos; Luar trata a reoferta
  limpando a fila antiga). Se ainda assim não fechar em +25 s, erro
  visível com orientação (mesma Wi-Fi, VPN/Tailscale desligada nos
  dois, isolamento AP do roteador) em vez de tela preta eterna.
- Versões: Eclipse 1.2.1 (versionCode 6), Luar 1.3.1 (versionCode 7),
  mesma chave de assinatura (instalam por cima), minSdk 29, targetSdk
  35, arm64-v8a + armeabi-v7a, verificados com `aapt2`/`apksigner`.
  Não testado em aparelho real nesta correção — aguardando reteste.

## Eclipse 1.3.0 / Luar 1.4.0 (2026-12-24) — PIN opcional, fluidez e descoberta
Teste real do Naofumi: **conectando e o vídeo abre** (correção do ICE
funcionou). Pedidos novos: PIN opcional, vídeo travando (stutter) e o
Luar não achando o host automaticamente.

### PIN opcional
- Eclipse: interruptor **"Exigir PIN"** na tela inicial (ligado por
  padrão, salvo em `Prefs.requirePin`). Desligado, o Luar conecta
  direto; o texto do cartão declara o risco: qualquer aparelho na
  mesma rede Wi-Fi consegue conectar e controlar — só em rede de
  confiança. Tela inicial/notificação mostram "PIN desativado"/"Sem
  PIN" quando desligado.
- Descoberta indica o PIN: atributo TXT `pin=1|0` no anúncio mDNS e
  campo `pin` na resposta do `probe` (abaixo). Luar mostra "com PIN"/
  "sem PIN" na lista; sem PIN (ou desconhecido) conecta direto.
- Protocolo: recusa agora tem motivo — `hello-denied` com
  `reason: pin-required|pin-wrong|protocol`. Conexão manual/IP tenta
  sem PIN; se o Eclipse exigir (ou PIN errado), a tela de transmissão
  do Luar pede o PIN num cartão e reconecta, sem voltar à lista
  (geração de sinalização evita a thread antiga derrubar a nova).
  Trocar o interruptor com o serviço no ar reanuncia o mDNS
  (`ACTION_REFRESH`) e vale na hora (leitura da preferência no hello).

### Descoberta automática robusta
- **Eclipse**: anúncio `_eclipse._tcp` com atributos `pin`/`model`,
  MulticastLock durante todo o serviço, reanúncio ao mudar de
  rede/IP (NetworkCallback Wi-Fi com debounce), ao ligar/desligar o
  PIN, a cada 3 min e 5 s após falha de registro. Sinalização agora
  é **uma thread por conexão**: a nova mensagem `probe` responde
  `{"t":"eclipse","name":...,"pin":bool,"busy":bool}` sem parear e
  sem derrubar quem já está conectado; timeout de 15 s até parear.
- **Luar**: MulticastLock durante a busca; reinício automático quando
  a descoberta para/falha e a cada 20 s enquanto nenhum host aparece;
  fila serial de resolução NSD (um por vez) preferindo IPv4
  (`getHostAddresses` no Android 14+); host que "some" no mDNS só é
  removido após 45 s (reanúncio do Eclipse gera some-e-volta); botão
  **"🔍 Procurar novamente"**; estado da busca na tela.
- **Varredura de sub-rede (plano B)**: se o mDNS não achar nada em
  4 s (e no botão/rodada periódica), o Luar tenta TCP na porta 8790
  dos endereços da faixa Wi-Fi atual (prefixo real, teto /24, 48 em
  paralelo, timeout de conexão 300 ms) e identifica o Eclipse pela
  resposta ao `probe` — nome e PIN vêm junto. IP manual e Tailscale
  (100.x) continuam como antes; a varredura é só da rede Wi-Fi local.

### Fluidez do vídeo (stutter)
- **Eclipse (encode)**: encoder por hardware com H.264 High Profile
  desligado e preferência de codec com **Constrained Baseline**
  (profile-level-id 42xxxx) primeiro — sem B-frames, decode mais leve
  no Luar. Bitrate por qualidade {mín, inicial, máx}: 960p
  {0,6/2,5/4 Mbps}, 1600p {0,8/5/8}, 2400p {1/8/12} — começa moderado
  e o controle de congestionamento sobe até o teto
  (`setBitrate` + `min/maxBitrateBps`); `degradationPreference =
  MAINTAIN_FRAMERATE` (baixa resolução antes de derrubar fps);
  prioridade de rede alta + DSCP. Captura casada com o envio:
  `adaptOutputFormat(w,h,60)` + `startCapture(w,h,60)` (tela de
  120 Hz não inunda o encoder). Padrão continua 1600p.
  Keyframe interval e jitter buffer não são expostos pela API Java do
  SDK (conferido no AAR: sem `setContentHint`/`jitterBufferTarget`);
  NACK/PLI são do próprio WebRTC. FEC explícito não foi ligado
  (semântica do `fecProtection` não documentada no SDK; NACK cobre a
  rede local e as estatísticas mostram NACK/PLI).
- **Wi-Fi de baixa latência** nos dois lados
  (`WIFI_MODE_FULL_LOW_LATENCY` + permissão `CHANGE_WIFI_STATE`):
  a economia de energia do rádio é causa clássica de jitter.
- **Luar (decode/render)**: decoder por hardware (DefaultVideoDecoder
  Factory), hardware scaler, `disableFpsReduction()`.
- **Estatísticas para diagnóstico por print**: menu ⋮ →
  "📊 Estatísticas do vídeo" no Luar (fps, Mbps, resolução, codec,
  quadros descartados, pacotes perdidos, jitter, ping, NACK, PLI,
  congelamentos, decoder) e linha de diagnóstico do Eclipse com
  fps/Mbps enviados, `qualityLimitationReason` (cpu/bandwidth) e
  encoder — juntos mostram se o gargalo é rede, encode ou decode.
- Versões: Eclipse 1.3.0 (versionCode 7), Luar 1.4.0 (versionCode 8),
  mesma chave de assinatura (instalam por cima), minSdk 29,
  verificados com `aapt2`/`apksigner`. Não testado em aparelho real
  nesta versão — aguardando teste do Naofumi (descoberta automática,
  PIN desligado/ligado, fluidez e print das estatísticas se travar).

## Gamepad de verdade: toque melhorado + Bluetooth HID (2026-12-24 ~19:00)

Feedback do Naofumi: conectou e transmitiu, mas "os controles virtuais
não funcionaram como deveria / não funciona como gamepad". E a
pergunta: "não tem como colocar um xinput no app host?"

### XInput no Android: o que existe e o que não existe
- XInput é API do Windows. No Android, gamepad de verdade =
  `InputDevice` com `SOURCE_GAMEPAD/JOYSTICK` reconhecido pelo sistema.
- **Sem root, app comum NÃO cria dispositivo de entrada virtual de
  sistema**: uinput exige root/permissão de sistema e
  `VirtualDeviceManager` não é API pública (conferido no android.jar
  do SDK 36: classe ausente do SDK público; é recurso privilegiado de
  dispositivos companheiros). Não há caminho legítimo por aí.
- **Via real sem root: Bluetooth HID** (`BluetoothHidDevice`, API
  pública desde o Android 9, subclasse `SUBCLASS2_GAMEPAD`). O Luar se
  apresenta como controle Bluetooth para o host; jogos que suportam
  gamepad reconhecem como controle físico. Implementado como modo
  opcional **"🕹️ Gamepad Bluetooth"** (menu ⋮ do Luar), toque continua
  padrão. Vídeo segue pelo Wi-Fi/WebRTC; só o controle vai por BT.

### Modo toque (padrão) — correções de comportamento
- **Dois canais de dados**: `control` confiável/ordenado para
  down/up/global/volume; `control-fast` sem ordem e sem retransmissão
  só para moves do analógico/toque. Antes tudo ia pelo canal confiável
  e a enxurrada de moves atrasava down/up (head-of-line blocking) —
  sensação de gamepad travado. Moves coalescidos (~100/s por
  ponteiro, sempre o mais novo) e com número de sequência: move
  atrasado depois do up é descartado no Eclipse, nunca repressiona.
- **Injeção no Eclipse** (`ControlAccessibilityService` reescrito):
  multi-toque simultâneo real (todos os ponteiros num lote só, strokes
  continuados — analógico segurado + botão A juntos); segmentos de
  12 ms; **duração mínima de pressão ~70 ms** (toque rápido não cai
  entre frames do jogo); métricas de tela em cache (antes
  `getRealMetrics()`/IPC a cada comando); se `dispatchGesture`
  recusar/cancelar, tenta de novo em seguida (antes o toque segurado
  morria e nunca voltava sem novo comando); move/up de ponteiro
  desconhecido ignorado (antes move criava toque preso sozinho).
- **Luar**: zona morta de 0,08 com reescala nos analógicos; deslizar
  o dedo no D-pad troca a direção sem soltar; dois dedos no mesmo
  botão só soltam quando o último sair; `ACTION_CANCEL` e ocultar
  botões soltam tudo no host (toque direto incluso — antes ficava
  pressionado lá).
- **Diagnóstico de comandos**: Luar conta enviados (↓/↔/↑/descartados)
  nas estatísticas; Eclipse conta recebidos/injetados/cancelados,
  mostra na linha de diagnóstico e manda `host-status` ao Luar a cada
  2 s. **Acessibilidade desligada no Eclipse** (vídeo ok, controles
  mortos em silêncio) agora avisa na tela do Luar e no diagnóstico.
- Mapeamento de coordenadas conferido: `videoRect` aspect-fit do
  renderer ↔ normalizado ↔ pixels reais do host; sem deslocamento
  conhecido. Botões precisam estar posicionados sobre os botões do
  jogo (modo edição) — é da natureza do toque injetado.

### Modo Gamepad Bluetooth HID (opcional)
- Descritor HID de gamepad: 16 botões, hat switch (D-pad com
  diagonais) e 4 eixos de 8 bits (X/Y esquerdo, Z/Rz direito).
  Botões na ordem convencional 1=A 2=B 3=X 4=Y 5=L1 6=R1 7=L2 8=R2
  9=Select 10=Start. Relatórios coalescidos a ~125/s, só quando muda.
- Fluxo: menu ⋮ → ligar (permissões Bluetooth runtime no Android 12+,
  aparelho visível por 5 min) → no Eclipse, parear pelo Bluetooth com
  o aparelho do Luar ("Luar Gamepad"), como um controle comum.
  Pareado uma vez, o Luar oferece reconectar direto e religa sozinho
  nas próximas sessões (preferência salva). Conectado, botões/
  analógicos (virtuais e gamepad físico ligado ao Luar) viram HID;
  toque direto na tela continua por toque. Desconectou, volta ao
  toque automaticamente.
- Limites honestos: alguns fabricantes desativam o perfil HID de
  dispositivo (registro falha → modo toque continua); botões podem
  aparecer numerados (1–10) em jogos/emuladores que só mapeiam
  controle genérico; sem vibração/rumble (sem relatório de saída);
  pareamento inicial é manual pelo host.

- Versões: Eclipse 1.4.0 (versionCode 8), Luar 1.5.0 (versionCode 9),
  mesma chave (instalam por cima), minSdk 29. Não testado em aparelho
  real nesta versão — teste: analógico segurado + A ao mesmo tempo;
  toque rápido repetido; estatísticas mostrando env/rec/inj; e o
  pareamento do Gamepad Bluetooth.

## Proporção da imagem / orientação (2026-12-24, Eclipse 1.4.1 / Luar 1.5.1)
Relato do Naofumi: Luar em horizontal com o host em retrato mostrava a
imagem toda esticada, impossível de mexer com touch. Refino dele: em
paisagem (jogo), manter a proporção original COM A TELA PREENCHIDA.
- **Causa**: a captura do Eclipse nascia num formato fixo (o da tela
  no início da sessão) e não acompanhava a rotação do host. O
  VirtualDisplay do MediaProjection tem tamanho fixo — host girando
  para retrato com a captura em paisagem faz o sistema espremer/
  esticar o conteúdo no formato antigo. No Luar, além disso,
  `onFrameResolutionChanged` trocava largura/altura de novo (o WebRTC
  já entrega dimensões rotacionadas — conferido no bytecode do SDK),
  o renderer não era centrado e a área de toque não era recalculada
  ao girar o Luar.
- **Eclipse 1.4.1**: `DisplayListener` durante a captura (debounce
  350 ms); ao girar o host, `adaptOutputFormat` +
  `capturer.changeCaptureFormat` para o novo tamanho real da tela
  (retrato = largura < altura; `currentWindowMetrics` API 30+,
  fallback `getRealMetrics`), sem reconectar — o WebRTC entrega as
  novas dimensões e o Luar se ajusta. Diagnóstico da tela inicial
  mostra "captura L×A (retrato/paisagem)".
- **Luar 1.5.1**: dimensões do quadro usadas como entregues (sem
  troca dupla); renderer centrado e dimensionado exatamente no
  retângulo do vídeo; **orientação automática por padrão** — host em
  retrato gira o Luar para retrato, host em paisagem volta para
  paisagem (menu ⋮ → "🔄 Orientação": gira com o host / travado
  horizontal / travado vertical, salvo em `luar-stream/orient-mode`;
  `configChanges` já existia, girar não recria nem reconecta).
- **Preencher tela em paisagem** (menu ⋮ → "🖼️ Preencher tela
  (paisagem)", padrão ligado, salvo em `luar-stream/fill-screen`):
  host e Luar em paisagem = aspect-fill, tela inteira ocupada na
  proporção original, com corte mínimo e simétrico nas bordas quando
  as proporções diferem (ex.: host 20:9 em tela 16:9 corta um pouco
  dos lados) e **zero deformação**. Host em retrato ou preenchimento
  desligado = aspect-fit com barras pretas, imagem inteira.
- **Touch**: renderer e gamepad usam o mesmo retângulo de vídeo
  (no fill ele passa da tela, centrado), então toque direto e botões
  mapeiam certo inclusive na área cortada — tocar na borda acerta o
  ponto visível correspondente. Toque direto começando fora da área
  do vídeo (barras pretas) é ignorado, não vira toque na borda do
  host. Área recalculada a cada mudança de layout/rotação.
- Limite: perfis de gamepad são proporcionais à tela — ao girar para
  retrato os botões acompanham proporcionalmente; para jogo em
  retrato vale ajustar um perfil no editor. Não testado em aparelho
  real nesta correção — aguardando teste do Naofumi.

## Eclipse 1.5.0 / Luar 1.6.0 (2026-12-24) — acessibilidade, configurações, som, overlay, tema escuro e latência do vídeo
Relatos do Naofumi: aviso de acessibilidade mesmo ativada; falta de
configurações (resolução, som etc.) no menu ⋮; imagem muito atrasada
mesmo em 5 GHz, com o toque respondendo quase instantâneo (gargalo no
pipeline de vídeo, não na rede/comandos). Pedidos extras: overlay e
tema escuro.

- **Falso aviso de acessibilidade**: detecção era só `instance != null`.
  Agora três estados (`ControlAccessibilityService.state`): viva /
  ligada nas configurações mas serviço não conectado (típico após
  atualizar o APK — desligar e religar uma vez resolve) / desligada.
  Detecção por AccessibilityManager + Settings.Secure. O Eclipse avisa
  o Luar na hora ao conectar/desconectar o serviço (listener) e também
  pela sinalização a cada ciclo (antes só pelo canal de dados); o
  `hello-ok` já leva o estado. Aviso no Luar diferencia os casos e a
  tela inicial do Eclipse mostra o cartão de status com orientação.
- **Configurações no Luar** (menu ⋮ durante o jogo e cartão na tela
  inicial, `StreamSettings`, salvas): resolução 960/1600/2400p, fps
  30/60, bitrate auto/baixo/médio/alto, som liga/desliga + volume,
  overlay, opacidade rápida dos botões, esconder o ⋮, tema. Vão no
  `hello` e em mensagem `settings` pela sinalização; o Eclipse aplica
  na hora (formato da captura + parâmetros do encoder) sem reconectar
  e responde `settings-applied` com estado do som/acessibilidade.
- **Som interno do host**: `AudioPlaybackCapture` no Eclipse com o
  mesmo aceite de MediaProjection. O SDK WebRTC não expõe entrada
  para esse áudio na faixa de mídia (o módulo dele só grava
  microfone — conferido no AAR), então os quadros vão pelo canal de
  dados rápido: pacotes de 10 ms, IMA ADPCM estéreo 32 kHz
  (~256 kbps), cabeçalho com preditor/índice por pacote (perda não
  dessincroniza), descarte se a fila do canal passar de 32 KB. Luar
  reproduz com AudioTrack de baixa latência, buffer alvo ~30 ms,
  descarte de quadro velho e volume ajustável. Limites: exige
  RECORD_AUDIO concedida ao Eclipse (pedida/explicada na tela
  inicial; sem ela, status "sem-permissao" e aviso no Luar) e apps
  podem bloquear a captura do próprio som (chega silêncio).
- **Overlay**: estatísticas sobre o vídeo com canto (4 opções),
  tamanho do texto e opacidade do fundo, salvos; o item do menu ⋮ e
  o interruptor das configurações são a mesma preferência. Opacidade
  dos botões virtuais também nas configurações rápidas. Botão ⋮ pode
  sumir após ~4 s (opcional) e volta ao tocar no canto superior
  direito (toque consumido só nessa área).
- **Tema escuro nos dois apps**: Claro (padrão BESTZONE verde/branco,
  inalterado para quem não mudar) / Escuro (verde BESTZONE sobre
  fundo escuro) / Seguir o sistema, salvo por app (`bestzone-ui`),
  aplicado em tela inicial, configurações/diálogos, grade de atalhos,
  editor de controle e menu da transmissão (repinta sem reconectar).
  `Ui` virou paleta mutável resolvida em `applyTheme()` por tela.
- **Latência do vídeo** (toque instantâneo ⇒ fila no pipeline):
  fonte de vídeo fora do modo screencast (quadro velho é descartado,
  não enfileirado); SDP sem NACK de vídeo nos dois lados
  (retransmissão segurava o jitter buffer; PLI mantido) e bitrate
  inicial/teto do H.264 no fmtp; tetos automáticos mais conservadores
  (3/6/9 Mbps, início 1,8/3,5/5,5) contra bufferbloat;
  `suspendBelowMinBitrate=false`; DSCP também no Luar; Wi-Fi de baixa
  latência conferido/reacendido nos ciclos dos dois apps. **Guarda de
  latência no Eclipse**: mede fila de envio (totalPacketSendDelay) e
  tempo de encode por quadro a cada 2 s; fila >180 ms ou encode acima
  do ritmo sobe um nível (bitrate ×0,65/×0,45/×0,3, fps 30 e resolução
  ×0,75/×0,6 nos níveis altos), folga sustentada desce — sem backlog
  crescente. Overlay/estatísticas do Luar mostram latência estimada
  por intervalo (rede RTT/2 + buffer de jitter + decode) e o
  diagnóstico do Eclipse mostra fila de envio/encode/nível do guarda.
  Limites do SDK conferidos no AAR: sem parâmetro Java de
  KEY_LATENCY do encoder nem jitterBufferTarget do receptor.
- Versões: Eclipse 1.5.0 (versionCode 10), Luar 1.6.0 (versionCode
  11), mesma chave, instalam por cima, minSdk 29, verificados com
  aapt2/apksigner. Não testado em aparelho real nesta versão.

## Retrato esticado — causa e correção (2026-12-24, Eclipse 1.5.1 / Luar 1.6.1)
Relato do Naofumi testando Eclipse 1.5.0 + Luar 1.6.0: imagem
esticada em modo retrato (paisagem preenchida estava ok).
- **Causa provável**: `captureSize()` no Eclipse lia o tamanho da
  tela via `WindowManager.getCurrentWindowMetrics()`. A partir de
  um serviço (contexto sem janela), esses bounds vêm da
  configuração do contexto e não acompanham a rotação real do
  aparelho — a captura nascia/ficava no formato da orientação em
  que o serviço começou (ex.: paisagem) e o conteúdo em retrato
  era espremido/esticado nesse formato antigo. O
  `DisplayListener` até disparava ao girar, mas o tamanho
  calculado nunca mudava, então nenhum `changeCaptureFormat`
  acontecia. No Luar, proporção/fill/touch já estavam corretos
  para o quadro recebido — o quadro já chegava deformado.
- **Correção Eclipse 1.5.1**: `captureSize()` lê direto do
  `Display` (`DisplayManager.getDisplay(DEFAULT_DISPLAY)` +
  `getRealMetrics()`, que consulta o estado atual e já vem na
  rotação vigente) a cada chamada. A resolução configurada
  (960/1600/2400p) limita o lado maior — em retrato, a altura —
  preservando a proporção, sem forçar paisagem sobre tela em pé.
  Rede de segurança: o ciclo de estatísticas (2 s) chama
  `maybeResizeCapture()`, corrigindo o formato mesmo se o
  listener perder a rotação ou as métricas assentarem depois do
  debounce (sem mudança, é no-op).
- **Correção Luar 1.6.1** (defensiva): `onFrameResolutionChanged`
  ignora dimensões zeradas e `updateVideoRect()` força
  `renderer.requestLayout()` ao trocar o retângulo, para a
  SurfaceView não desenhar um quadro retrato esticado na medida
  paisagem anterior. Fill continua só em paisagem; retrato é
  aspect-fit na proporção original, e o touch usa o mesmo
  retângulo do vídeo (com/sem barras).
- Versões: Eclipse 1.5.1 (versionCode 11), Luar 1.6.1
  (versionCode 12), mesma chave (instalam por cima), minSdk 29,
  verificados com aapt2/apksigner. Não testado em aparelho real
  nesta correção — teste: host em retrato desde o início da
  sessão; girar para paisagem (jogo) e voltar para retrato no
  meio da sessão; paisagem continua preenchida sem deformar;
  touch preciso em retrato. Se ainda esticar, print do overlay
  do Luar (mostra L×A do quadro) + diagnóstico do Eclipse
  (mostra "captura L×A (retrato/paisagem)") localiza o lado.

## Gamepad via Shizuku (Eclipse v1.6.0 / Luar v1.7.0, autorizado pelo usuário)

Pergunta dele: "Tem como adicionar função de controle como se fosse USB?"
e depois "Se precisar usa o shizuku". Prioridade definida: Shizuku >
cabo USB > limites.

- **Gamepad USB literal sem root: não dá.** Um Android comum não se
  apresenta como dispositivo USB HID para outro aparelho: gadget USB
  (configfs) exige root/kernel, e a API pública de acessório USB é o
  contrário (o Android é o host). Controle físico plugado no Luar via
  OTG já funcionava; Gamepad Bluetooth HID já cobria "controle de
  verdade" sem fio, mas exige proximidade (~10 m).
- **Com Shizuku (shell/ADB sem root, via depuração sem fio): dá.**
  Interruptor "🕹️ Gamepad via Shizuku" no Eclipse (desligado por
  padrão). Com o app Shizuku instalado, ativado e o Eclipse autorizado
  nele, o Eclipse liga um serviço do usuário no processo shell
  (`ShizukuGamepadService`, AIDL `IShizukuGamepad`) que injeta pelo
  `IInputManager`: `KeyEvent` com `SOURCE_GAMEPAD` (A/B/X/Y, L1/R1/
  L2/R2, D-pad, Start/Select) e `MotionEvent` com `SOURCE_JOYSTICK`
  (analógicos, hat do D-pad, gatilhos analógicos L2/R2), com heartbeat
  de 50 ms enquanto o analógico estiver fora do centro e retorno ao
  centro se o Luar sumir por 2 s. Dependências oficiais
  `dev.rikka.shizuku:api/provider:13.1.5` (Maven Central, baixadas
  pelo fetch-deps.py); o Shizuku em si NÃO é embutido — app separado.
- **Fluxo:** host-status/hello-ok carregam `pad=true` quando o serviço
  está pronto; o Luar troca sozinho de toques para eventos semânticos
  (`pad` pelo canal confiável, `pad-axis` pelo rápido) e mostra no
  menu ⋮ "Gamepad via Shizuku (host): ativo ✓". Bluetooth conectado
  tem prioridade sobre o Shizuku; sem nenhum dos dois, volta ao modo
  toque. Toque direto na tela continua por acessibilidade.
- **Estados tratados com orientação na tela do Eclipse:** não
  instalado, não ativado, sem permissão (botão autoriza), conectando,
  ativo (com diagnóstico uid/injeção/uinput), erro. Binder
  recebido/morto do Shizuku reavalia sozinho.
- **Limites honestos:** Shizuku precisa ser reativado após reiniciar o
  aparelho (sem root não sobe no boot; ativação pela depuração sem
  fio/pareamento). Não é um `InputDevice` registrado no sistema —
  `/dev/uinput` normalmente não é acessível ao shell (o diagnóstico no
  cartão confere no aparelho); é injeção de eventos com origem de
  gamepad, que a imensa maioria dos jogos/emuladores aceita, mas um
  jogo que exija dispositivo listado pode não enxergar. Sem rumble.

## Controle por cabo USB (mesma entrega)

- Cabo USB + tethering USB (vínculo USB) em um dos aparelhos cria uma
  rede cabeada entre os dois; vídeo e comandos vão pelo fio, com
  latência menor que no Wi-Fi e sem depender dele.
- Eclipse mostra todos os IPs classificados (🔌 USB/Ethernet primeiro,
  Wi-Fi, ponto de acesso, Tailscale/VPN) e cartão "🔌 Controle por
  cabo USB" com status do cabo detectado + botão para as configurações
  de tethering. Luar idem, e a varredura de descoberta agora varre
  TODAS as redes locais (Wi-Fi + cabeada via TRANSPORT_ETHERNET e
  interfaces rndis/usb/eth), marcando o host achado pelo cabo com
  "🔌 cabo USB" na lista. IP manual continua valendo.

## Visual gamer + boas-vindas + automações (Eclipse 1.7.0 / Luar 1.8.0)

- **Interface gamer (padrão novo):** tema escuro com neon verde
  BESTZONE vira o padrão ("Gamer" nas configurações); claro
  verde/branco continua disponível e "seguir o sistema" idem.
  Cartões com recortes angulares estilo HUD (cantos alternados
  pequeno/grande), glow neon (sombra colorida), botões com
  gradiente + ripple, tipografia condensada forte nos títulos,
  topo hero em gradiente com o personagem do Naofumi (arte dele,
  `res/drawable-nodpi/naofumi.png`) como mascote nos dois apps,
  estados vazios ilustrados (nenhum host/nenhum atalho), lista de
  hosts como cartões HUD e grade de atalhos como biblioteca de
  jogos (3 colunas, capas/ícones grandes). Ícones refeitos sobre
  fundo escuro com neon.
- **Botão principal do Eclipse:** "▶ Iniciar transmissão" gigante
  (88dp, neon com glow forte) logo abaixo do topo, o elemento mais
  destacado da tela. Ativo vira "● AO VIVO — Parar transmissão"
  (vermelho neon, mesmo destaque); aguardando captura vira
  "Autorizar captura agora".
- **Boas-vindas:** primeira abertura dos dois apps mostra tela com
  mascote em destaque, nome, frase e passo a passo rápido +
  "Começar" (no Luar, pede as permissões de Bluetooth do modo
  gamepad BT ao começar). Não repete; botão "👋 Rever boas-vindas"
  no cartão "Como funciona".
- **Autorização de captura — máximo legítimo sem root:** o Android
  exige o aceite do usuário para criar a projeção (Android 14+:
  token de uso único para criar o VirtualDisplay); nenhum app sem
  root pula isso — Shizuku/shell não concede consentimento de
  MediaProjection de outro app (não é permissão runtime nem appop
  que o shell aprove), e acessibilidade clicando no diálogo seria
  contorno frágil, não implementado. O que foi feito: a sessão de
  captura autorizada fica VIVA entre clientes — desconectou o
  Luar, reconecta sem novo aceite enquanto o Eclipse estiver no
  ar (mesmo VirtualDisplay reutilizado, só `changeCaptureFormat`).
  Novo aceite só ao parar a transmissão, reiniciar o aparelho ou
  o sistema encerrar a projeção. Indicador de captura do Android
  continua visível o tempo todo.
- **Reconexão automática (Luar):** queda de sinalização/ICE após
  parear (ou erro do host) agenda reconexão ao mesmo IP com o PIN
  da sessão, espera crescente 2/5/10/15/20/30s, até 8 tentativas,
  estado "🔄 Reconectando… tentativa X/8" sobre o último quadro,
  sem voltar à lista e sem reabrir a grade de atalhos. ICE
  instável por 8s também dispara. Desiste no cap (erro com
  orientação) ou ao tocar Sair. Eclipse aceita a reconexão
  substituindo a sessão morta (um cliente por vez), mantém a
  captura viva e mostra "Luar reconectou ✓".
- **Auto-conectar ao abrir (Luar):** após a primeira conexão
  manual bem-sucedida, salva último host (IP/porta/PIN/nome) e ao
  abrir entra direto na grade/transmissão, com botão visível
  "✕ Cancelar e voltar à lista" durante a tentativa. Host sem
  resposta em ~poucos segundos (timeout curto + 1 retry) volta
  para a lista com descoberta rodando. Interruptor "Conectar
  automaticamente ao abrir" nas configurações (ligado por padrão).

## Configurações acessíveis durante a transmissão (Luar 1.8.1)

- **Causa do relato** ("precisa desconectar para mexer na
  resolução"): a tela ⚙️ Configurações já existia e aplicava sem
  reconectar, mas a entrada dela era o penúltimo item de um menu ⋮
  com 11 itens SEM rolagem — em paisagem os últimos itens caíam
  fora da tela e ficavam inalcançáveis.
- **Correção (só Luar; Eclipse não mudou):** menu ⋮ reorganizado —
  "⚙️ Configurações (resolução, som, overlay…)" em destaque no
  TOPO, abrindo o diálogo sobre a transmissão (fechar volta ao
  vídeo); atalhos rápidos fixos logo abaixo (qualidade
  960/1600/2400p, 30/60 fps, som liga/desliga, com o selecionado
  destacado, aplicando sem fechar o menu); o restante dos itens
  em área rolável com altura máxima da tela, então nada fica fora
  do alcance em paisagem nem em retrato.
- **Aplicação sem reconectar conferida de ponta a ponta:**
  atalho/diálogo → `onSettingsChanged` → mensagem `settings` pela
  sinalização → Eclipse `applySettings` (`changeCaptureFormat` +
  `adaptOutputFormat` + `tuneVideoSender`, som liga/desliga) →
  resposta `settings-applied`, que o Luar agora confirma na tela
  ("✓ Aplicado sem desconectar: 1600p · 60 fps"). Mudar resolução
  não exige renegociação: o WebRTC acompanha o novo formato.

## Vídeo preso em 0,4 Mbps — guarda recalibrada (Eclipse 1.7.1 / Luar 1.8.2)

- **Relato com foto do overlay (24/12 21:14):** rede excelente
  (ping 7 ms, 0 perdas, jitter 22 ms) e vídeo preso em
  0,4 Mbps · 324×720 · ~25–31 fps, buffer de jitter 230 ms,
  com 960p/60 fps/bitrate baixo configurados.
- **Causa (conta fecha):** bitrate "baixo" em 960p tinha teto de
  1,5 Mbps e a guarda de latência no nível 3 multiplicava por
  0,3 → teto efetivo de 0,45 Mbps. A guarda antiga subia de
  nível num único poll de 2 s (encode > ~21 ms bastava) e descia
  devagar (3 polls calmos por nível + cooldown), prendendo a
  sessão no mínimo mesmo com rede perfeita; nível ≥2 também
  cortava o fps para 30 e a resolução para ×0,6 (o 324×720 é
  432×960 reduzido pela adaptação interna do WebRTC sob bitrate
  minúsculo).
- **Correção:** bitrates sãos por qualidade/modo (960p: auto até
  5, baixo até 3, médio até 4,5, alto até 6 Mbps; 1600p:
  8/4/6,5/10; 2400p: 12/5/9/14), começando perto do teto para o
  GCC sondar para cima; guarda só age com sobrecarga SUSTENTADA
  (3 polls ≈ 6 s de fila do pacer > 250 ms ou encode > 40 ms),
  distingue motivo (bandwidth/cpu), corta só o teto e pouco
  (×0,85/0,7/0,55) com piso jogável (2/2,5/3 Mbps), recupera
  rápido (2 polls calmos descem um nível), fps só cai no nível
  3, resolução ×0,85/0,75 no máximo, e reseta a cada sessão
  nova. `setBitrate` só quando o perfil muda (chamar a cada
  ajuste reiniciava a estimativa e o GCC nunca subia);
  `scaleResolutionDownBy = 1.0` explícito.
- **Buffer de jitter:** o SDK WebRTC não expõe
  `jitterBufferTarget`/playout delay no Java (conferido no AAR:
  `RtpReceiver` sem esse controle) — o ataque é na fonte: fps
  regular na resolução configurada e bitrate sem teto artificial
  fazem o buffer cair sozinho.
- **Diagnóstico:** overlay do Luar ganha linha "🎯 alvo host até
  X Mbps · guarda nível N (motivo) · limitação cpu/bandwidth/
  none" (via host-status); diagnóstico do Eclipse mostra alvo,
  nível/motivo da guarda e limitação sempre. Rótulos de bitrate
  nas configurações mostram os tetos em Mbps.
- Versões: Eclipse 1.7.1 (versionCode 14), Luar 1.8.2
  (versionCode 16), mesma chave (instalam por cima), minSdk 29.
  Não testado em aparelho real nesta correção — o teste é ele:
  mesma cena da foto, overlay deve mostrar alvo ≥ 3 Mbps,
  guarda nível 0, resolução com lado maior 960 e buffer caindo.

## Bitrate máximo de 15 Mbps (Eclipse 1.7.2 / Luar 1.8.3)

- Pedido dele em 24/12 ~21:20, logo após a guarda recalibrada:
  opção de até 15 Mbps. Novo modo de bitrate 4, **"Máximo — até
  15 Mbps"**, ao lado de automático/baixo/médio/alto (tetos
  anteriores mantidos: alto 6/10/14 Mbps por resolução).
- Tabela do Eclipse (`bitrateProfile`): modo máximo =
  {mínimo, inicial, teto} 960p {1,5, 6, 15}, 1600p {2,5, 10, 15},
  2400p {3, 12, 15} Mbps. O teto de 15 vale em qualquer
  resolução; em 960p acima de ~6 Mbps não melhora a imagem —
  aviso curto no rótulo das configurações e toast ao escolher
  pelo atalho rápido em 960p, mas a escolha dele é respeitada.
- Onde fica: ⚙️ Configurações da transmissão do Luar (seção
  "Bitrate máximo", com os tetos nos rótulos) e atalhos rápidos
  do menu ⋮ durante a transmissão (Auto/Baixo/Médio/Alto/
  15 Mbps), aplicando na hora sem desconectar. Preferência
  salva (`set-bitrate`); resumo mostra "máximo (até 15 Mbps)".
- A guarda de latência continua como proteção (só sobrecarga
  sustentada, corta pouco, piso jogável), mas o alvo normal do
  modo máximo é 15 Mbps — o overlay mostra "🎯 alvo host até
  15.0 Mbps" com a guarda em nível 0; quem limita em rede boa
  é a estimativa do GCC, não um teto nosso.
- Versões: Eclipse 1.7.2 (versionCode 15), Luar 1.8.3
  (versionCode 17), mesma chave (instalam por cima), minSdk 29.
  Não testado em aparelho real nesta entrega.

## Tailscale ponta a ponta (Eclipse 1.7.3 / Luar 1.8.4)

- Bug dele em 24/12 ~21:37 (print do Eclipse): com a VPN do
  Tailscale ativa, a tela dizia "sem rede local no momento" e,
  digitando o IP 100.x no Luar, a sinalização não respondia.
- Causa da listagem: `localIps()` filtrava só
  `isSiteLocalAddress()`, e 100.64.0.0/10 (faixa do Tailscale)
  NÃO é site-local para o Java — o IP da TUN era descartado.
  Agora o Eclipse lista Wi-Fi, cabo USB/Ethernet e
  "🌐 Tailscale" (TUN + 100.64/10); 100.64/10 fora de TUN é
  CGNAT da operadora e continua fora. Sem nenhum IP, a tela
  diz "sem rede no momento (Wi-Fi, cabo USB ou Tailscale
  desligados)" — nunca "sem rede local" com Tailscale ligado.
- Sinalização: servidor TCP 8790 com bind explícito em
  0.0.0.0 (todas as interfaces, incluindo a TUN); nenhum
  filtro de sub-rede no `handleClient`. Diagnóstico do
  Eclipse mostra a origem do pareamento ("via 🌐 Tailscale
  (100.x)" ou "via rede local"). Se mesmo assim não
  responder, a orientação na tela é conferir a exclusão de
  apps da VPN no app do Tailscale (Eclipse/Luar excluídos
  quebram a rota de volta) e mesma conta/tailnet — o
  Android/HyperOS não exige permissão extra para aceitar
  conexão entrante via VPN com o serviço em primeiro plano.
- ICE pela rota 100.x: `PeerConnectionFactory.Options` nos
  dois apps com `networkIgnoreMask = ADAPTER_TYPE_LOOPBACK`
  (explícito: NÃO ignorar VPN), para o candidato host da TUN
  ser coletado; `candidateNetworkPolicy=ALL` já estava. A
  reescrita `.local`→IP usa o IP do socket de sinalização —
  via Tailscale é o 100.x do parceiro, correto nos dois
  sentidos. STUN público segue como reserva.
- Luar: campo manual explica que a busca automática (mDNS/
  varredura) não atravessa o Tailscale e o caminho é o IP
  100.x manual/salvo; auto-conectar e reconexão já usam o
  IP salvo e funcionam com 100.x. Prazo de conexão TCP maior
  para 100.x (15 s, relay DERP pode demorar) e mensagem de
  "sem resposta" específica do Tailscale. Estatísticas
  mostram "conexão 🌐 Tailscale (100.x)" ou "rede local".
- Versões: Eclipse 1.7.3 (versionCode 16), Luar 1.8.4
  (versionCode 18), mesma chave (instalam por cima), minSdk
  29. Não testado em aparelho real nesta correção — o teste
  é: Tailscale ligado nos dois (mesma conta), Eclipse mostra
  o IP 🌐, digitar esse 100.x no Luar e conectar.

## ICE via Tailscale — candidato da TUN (Eclipse 1.7.4 / Luar 1.8.5)

- Bug dele em 24/12 22:06 (print do Eclipse v1.7.3): IP 🌐
  Tailscale listado, sinalização pareou pelo 100.x, oferta/
  resposta trocadas, cand env 22 rec 10 aplic 10, mas vídeo
  0.0 Mbps — ICE nunca fechou. Nenhum `.local→IP` no Eclipse:
  os candidatos do Luar vieram sem máscara e sem host 100.x.
- Causa provável (verificada no bytecode do SDK 150):
  `NetworkMonitorAutoDetect` lista redes de um cache alimentado
  por `NetworkRequest` com `NET_CAPABILITY_INTERNET`
  (`requestVPN` só remove `NOT_VPN`). A VPN do Tailscale sem
  exit node não tem capability INTERNET, então a TUN ficava
  fora da lista e nenhum candidato host 100.x era coletado nos
  dois lados; os checks saíam de sockets Wi-Fi/5G para o 100.x
  do parceiro e morriam (origem errada p/ a TUN). Correção:
  field trial `getAllNetworksFromCache:false` no
  `PeerConnectionFactory.initialize` dos dois apps — sem o
  cache, o monitor enumera TODAS as redes via
  `ConnectivityManager.getAllNetworks()`, incluindo a TUN.
- Modo Tailscale limpo (sinalização por 100.64/10): sem STUN,
  sem candidatos TCP, `networkPreference=VPN`, e filtro nos
  dois sentidos — só anuncia/aceita candidato host 100.x (ou
  `.local`, reescrito p/ o 100.x do parceiro). srflx atrás de
  CGNAT e IPv6/outras interfaces só geravam pares impossíveis.
  Na rede local, comportamento anterior intacto.
- Diagnóstico novo nos dois apps: estado ICE persistente no
  Eclipse e contadores `host100 env/rec` + descartados — o
  print mostra se o candidato da TUN existe (env/rec ≥ 1) e
  se o ICE chegou a connected/completed.
- Versões: Eclipse 1.7.4 (versionCode 17), Luar 1.8.5
  (versionCode 19), mesma chave (instalam por cima), minSdk
  29. Correção pronta p/ testar, NÃO declarada corrigida:
  Tailscale nos dois mesma conta, IP 🌐 no Luar, conferir
  `host100 env/rec ≥ 1` e ICE connected no diagnóstico.
  Nada publicado no GitHub (release v1.0.0 segue com
  1.7.3/1.8.4; nova release só após teste + aprovação dele).

## Tailscale: filtro sem inanição + diagnóstico que prova (Eclipse 1.7.5 / Luar 1.8.6)

- Print dele 24/12 23:15 (Eclipse 1.7.4): `cand env 2 rec 0
  aplic 0 · ICE checking · host100 env 2 rec 0 · cand
  descartados 2`. Leitura no código: o field trial funcionou
  no Eclipse (host100 env 2 = candidato da TUN coletado e
  anunciado); `rec 0` = NENHUMA mensagem `ice` do Luar nesta
  sessão (o contador sobe antes do filtro de recepção);
  `descartados 2` eram candidatos LOCAIS do Eclipse filtrados
  no anúncio — o rótulo único misturava anúncio x recepção.
  Ou seja: o Luar não anunciou candidato nenhum (filtro dele
  comeu tudo sem host100/.local coletado naquele aparelho, ou
  aparelho ainda sem a versão nova) e o ICE ficou sem par.
- Bytecode do SDK conferido de novo: `NetworkMonitor` é
  singleton, mas cada factory nova registra observador nativo
  e recebe `getActiveNetworkList()` fresco (com o field trial,
  `ConnectivityManager.getAllNetworks()`); o callback de rede
  continua exigindo INTERNET, então TUN que sobe DEPOIS da
  factory não dispara re-enumeração — factory nova por
  conexão (Luar já fazia; agora também descarta a antiga).
- Correção anti-inanição nos dois apps: candidato fora da TUN
  não é mais descartado, é RETIDO. Se a coleta terminar (ou
  6s) sem nada anunciado, os retidos são anunciados mesmo
  assim; se em 5s nenhum host100 do parceiro chegar, os
  retidos dele são aplicados. Filtro vira preferência, nunca
  parede — e o diagnóstico marca `⚠️ fallback` dos dois lados.
- Diagnóstico que prova no print: versão própria + versão do
  parceiro (hello/hello-ok levam `v`; parceiro sem versão =
  app antigo no outro aparelho), contadores separados
  `filtrados no anúncio` x `filtrados do parceiro`, estado da
  coleta ICE, host100 env/rec e, no Luar, `minha TUN 100.x ✓/—`
  (TUN detectada via NetworkInterface; `—` = Tailscale
  desligado ou Luar excluído da VPN).
- Versões: Eclipse 1.7.5 (versionCode 18), Luar 1.8.6
  (versionCode 20), mesma chave, instalam por cima, minSdk 29.
  Correção pronta p/ testar, NÃO declarada corrigida:
  atualizar OS DOIS aparelhos, fechar e reabrir os apps,
  conectar pelo IP 🌐; se travar, print dos dois diagnósticos
  (versões + host100 env/rec + filtrados + fallback dizem onde
  parou). Nada publicado no GitHub sem aprovação dele.

## Tailscale: relay UDP da TUN + candidato sintético (Eclipse 1.7.6 / Luar 1.8.7)

- Print dele 24/12 23:33 (Eclipse 1.7.5 + Luar 1.8.6, versões
  novas dos dois lados ✓): `cand env 2 rec 2 aplic 2 · ICE
  checking · host100 env 2 rec 0 · filtrados no anúncio 2 ·
  filtrados do Luar 2 · ⚠️ fallback`. Leitura: o Eclipse
  coleta/anuncia host100; o Luar anunciou 2 candidatos, NENHUM
  host100 — o WebRTC no aparelho do Luar não coletou a TUN,
  mesmo com field trial `getAllNetworksFromCache:false`,
  factory nova por conexão, permissões idênticas
  (ACCESS_NETWORK_STATE nos dois) e initialize idêntico.
- Causa (bytecode SDK 150, `NetworkMonitorAutoDetect`):
  mesmo enumerando `ConnectivityManager.getAllNetworks()`,
  `networkToInfo()` descarta a rede se `getLinkProperties()`
  ou interfaceName forem nulos, ou se `getNetworkState()`
  (baseado no `getNetworkInfo()` depreciado) mapear para
  `CONNECTION_NONE`. Para a rede VPN isso varia por
  fabricante/versão do Android: no POCO F5 a TUN entra, no
  aparelho do Luar não. A sinalização TCP pelo 100.x prova
  que o Luar está dentro da VPN e a TUN roteia — quem não
  enxerga a TUN é só a enumeração do WebRTC.
- Correção de verdade (não outro fallback): `TunUdpRelay`
  nos dois apps. Se a coleta terminar sem candidato host100
  no modo Tailscale, o app sobe um socket UDP próprio preso
  ao IP 100.x da TUN (visível via NetworkInterface) e anuncia
  candidato host SINTÉTICO (mesmo ufrag/prioridade/mline do
  candidato real coletado, endereço = TUN IP, porta = relay).
  O relay faz ponte relay ⇄ socket ICE local
  (endereço:porta do candidato coletado): checks do parceiro
  chegam pela TUN e são entregues ao ICE com origem =
  candidato sintético; resposta/mídia do ICE volta ao relay
  e sai pela TUN ao parceiro (endereço aprendido do 1º
  pacote). Para o ICE é par host↔host comum; DTLS/SRTP,
  vídeo, som e dados passam sem saber do relay. ICE restart
  reaponta o relay para a nova porta local. Diagnóstico:
  `relay TUN ✓ porta X pacotes ↓n ↑n` nos dois apps.
- Versões: Eclipse 1.7.6 (versionCode 19), Luar 1.8.7
  (versionCode 21), mesma chave, instalam por cima, minSdk
  29, verificados aapt2/apksigner. Correção pronta p/
  testar, NÃO declarada corrigida: atualizar OS DOIS,
  fechar/reabrir, conectar pelo IP 🌐; sucesso = vídeo +
  ICE connected + `host100 rec ≥1` no Eclipse e `relay TUN
  ✓` com pacotes subindo no Luar. Se travar, print dos dois
  diagnósticos. Nada no GitHub sem aprovação dele.

## Anúncio garantido + relay bindNetwork (2026-12-24 23:50, Eclipse 1.7.7 + Luar 1.8.8)

- Print dele 23:50 (1.7.6/1.8.7): Eclipse host100 env 3, cand
  rec 0 — NENHUMA mensagem de candidato do Luar na sessão, nem
  o sintético do relay (na sessão anterior chegaram 2 fora da
  TUN). Fragilidades achadas no código: anúncio dependia só do
  fim da coleta ou de timer único de 6s; contadores subiam
  ANTES do envio e `sendSignal`/`send` engoliam erro/socket
  nulo em silêncio; contadores da rodada não zeravam no ICE
  restart (`iceLocalTailscale>0` antigo bloqueava o anúncio
  do relay na rodada nova); relay v1 preso só ao IP da TUN
  via NetworkInterface (se a interface não aparece, nem sobe).
- Relay v2 (`TunUdpRelay`, dois sockets): perna TUN com
  `Network.bindSocket()` na rede VPN (TRANSPORT_VPN via
  ConnectivityManager.getAllNetworks) + bind no IP 100.x,
  com fallbacks bindNetwork wildcard → IP → wildcard; perna
  local é socket comum (bindNetwork forçaria a perna local
  para dentro do túnel e o Tailscale descartaria). ICE local
  vê o parceiro no endereço do socket local (prflx); mídia
  volta e sai pela TUN com origem = candidato sintético.
  Endereço do parceiro e do socket ICE aprendidos dos
  pacotes; sem saber o IP local do ICE (molde .local/IPv6),
  entrega em todos os IPv4 locais na porta do ICE.
- IP 100.x próprio por cadeia de fontes: interface tun* →
  LinkProperties da rede VPN → endereço local do socket de
  sinalização (sinalização pelo 100.x prova o endereço TUN).
  Fonte vai ao diagnóstico (`TUN via interface/linkprops/
  sinalização`, `VPN visível ✓/—`).
- Anúncio garantido por construção (`ensureAnnounced` nos
  dois apps, chamado no tick de diagnóstico/poll + timers
  2s/6s + 1,2s após primeiro candidato retido): relay
  sintético assim que há molde, sem esperar coleta complete;
  re-anúncio a cada 8s enquanto ICE não fecha; retidos fora
  da TUN como último recurso (6s sem nada / 12s preso).
  Sintético vai por trickle `ice` E mensagem própria
  `tun-candidate`; receptor deduplica pelo texto, conta por
  tipo (host100/outros/dup), aceita tardio em qualquer
  momento e, no Eclipse, candidato após ICE failed dispara
  nova oferta (throttle 10s). Contadores só com envio
  confirmado; falhas de envio no diagnóstico. Rodada ICE
  (restart) zera contadores/dedupe/anúncio do relay.
- Diagnóstico dos dois: versões, env por tipo
  host100/relay/outros, rec host100/outros/dup, último
  candidato do parceiro há Xs, falhas de envio, re-anúncios,
  TUN via fonte, VPN visível, relay porta/modo
  (bindNetwork+IP/bindNetwork/IP/wildcard⚠️)/pacotes ou
  motivo de não subir.
- Versões: Eclipse 1.7.7 (versionCode 20, 20.270.170 B,
  SHA-256 8a9dd8bf…), Luar 1.8.8 (versionCode 22,
  20.206.812 B, SHA-256 c06f5d72…), mesma chave BESTZONE
  (cert 85f47b73…), instalam por cima, minSdk 29,
  verificados aapt2/apksigner. Correção pronta p/ testar,
  NÃO declarada corrigida. Roteiro: atualizar OS DOIS,
  fechar/reabrir, Tailscale nos dois mesma conta, IP 🌐 no
  Luar; sucesso = vídeo + ICE connected + host100 rec ≥1
  no Eclipse + relay TUN ✓ modo bindNetwork… com pacotes
  ↓/↑ no Luar. Se travar, print dos DOIS diagnósticos —
  o do Luar é essencial desta vez. Nada no GitHub sem
  aprovação dele (v1.0.0 segue 1.7.3/1.8.4).

## Input lag — teto do buffer de jitter (2026-12-25, Eclipse 1.7.8 / Luar 1.8.9)

Pedido dele após o Tailscale fechar: refinar para menor input lag.
Medição dele via Tailscale (POCO F5 host, Moto G100 controle): latência
estimada ~214 ms = rede 25 + **buffer 181** + decode 7; ping 50 ms,
jitter 40 ms, 19 fps, 5,4 Mbps (alvo 8), descartados 78, congelamentos
19. O buffer de jitter do receptor é o maior pedaço — o estimador do
WebRTC mira alto com jitter de 40 ms e quadros grandes a 19 fps.

- **Luar**: a API Java do SDK 150 não expõe `jitterBufferTarget`
  (conferido no classes.jar); o caminho é o field trial
  `WebRTC-ForcePlayoutDelay/min_ms:0,max_ms:N/` (conferido nas strings
  do .so, com parâmetros min_ms/max_ms), que limita o atraso de
  reprodução. É teto adaptativo: rede calma fica abaixo sozinha;
  jitter alto corta o excesso. Nova configuração "Latência (input
  lag)" nas configurações da transmissão: **Equilibrada** (padrão,
  teto 120 ms) e **Mínima** (teto 60 ms, mais descartes/congelamentos
  em rede instável). Trial é lido uma vez por processo no
  `initialize()` — trocar o modo vale ao reabrir o Luar (avisado na
  tela); o restante das configurações segue aplicando sem desconectar.
  Não re-inicializamos o WebRTC no meio do processo (risco de crash
  sem poder testar aqui). Efeito esperado: buffer ~181 → ~90–120 ms
  (equilibrada) ou ~50–70 ms (mínima) no mesmo cenário Tailscale.
- **Eclipse**: field trial `WebRTC-Video-Pacing/pacing_factor:4/`
  (padrão 2,5) para esvaziar a fila do pacer mais rápido. Não usamos
  `WebRTC-ForceSendPlayoutDelay` no host para não disputar com o teto
  do receptor (fonte única = Luar). Encoder já é hardware, H.264
  Constrained Baseline sem B-frames; o SDK não expõe KEY_LATENCY do
  MediaCodec (sem trial nem injeção de MediaFormat na factory), então
  encode fica como está — medido e mostrado no overlay.
- **Diagnóstico**: Eclipse manda `encodeMs`/`pacerMs` no host-status;
  overlay do Luar mostra buffer com teto/modo aplicados e linha
  "input lag estimado" = ping + encode + fila + buffer + decode
  (captura/render ~1 quadro fora da conta).
- **Ponte UDP** (dois apps): threads do relay com prioridade máxima e
  DSCP EF (0xB8) no socket do túnel.
- Toque conferido e sem regressão: moves coalescidos a ~100/s pelo
  canal rápido sem retransmissão, down/up pelo confiável.
- 19 fps com 60 configurados: limitação "none" e bitrate abaixo do
  alvo indicam fonte (tela pouco móvel/VirtualDisplay só entrega
  quadro quando muda), não teto nosso; fps de envio já aparece no
  diagnóstico do Eclipse para comparar.
- Riscos: teto agressivo demais = mais quadros descartados e
  congelamentos quando o jitter passar do teto (por isso padrão
  equilibrada 120 ms); pacing 4 pode aumentar rajada/jitter em link
  apertado (overlay mostra jitter/fila para comparar). Áudio (canal de
  dados, buffer ~20–30 ms) fica menos adiantado em relação ao vídeo.
