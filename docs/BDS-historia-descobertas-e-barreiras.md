# BDS oficial no Meu Android NAS — história, descobertas e barreiras

> **English abstract:** Between December 10–12, 2026, we tried to run the official Mojang Bedrock Dedicated Server (BDS 1.26.70.3, Linux x86_64) inside the Meu Android NAS app on a Samsung Galaxy A06 (Android 16), via box64 + Termux glibc. The server itself ran: vanilla world, Survival, `Accepting clients`. A Minecraft Bedrock 26.70 client on the same LAN reached signaling, but joining never completed: BDS's SDP answers contained **zero ICE candidates**, and later configurations stalled ICE gathering for ~10 s cycles ending in HTTP 504. Root cause family: Android denies interface enumeration to untrusted apps (`getifaddrs` EACCES, SELinux blocks `RTM_GETLINK` netlink, `/proc/net` restricted — AOSP behavior since Android 10, not Samsung-specific), and BDS/libwebrtc inside emulation cannot see/bind a usable local interface. We also tested a bridge architecture (LAN discovery on UDP 7551 + mini-host NetherNet + Transfer to an external BDS on Aternos), which got as far as the client seeing the LAN server and sending CONNECTREQUEST. On December 12, 2026, the project decided to keep only PocketMine-MP (which works) and remove the BDS/bridge attempts from the app (v7.10). This document preserves everything learned, for the community. No Mojang binaries were ever redistributed; BDS was downloaded at runtime from minecraft.net under Mojang's EULA.

**Período:** 10–12 de dezembro de 2026
**Aparelho servidor:** Samsung Galaxy A06, Android 16
**Cliente:** Minecraft Bedrock 26.70, outro aparelho na mesma rede Wi-Fi
**BDS:** 1.26.70.3 (Linux x86_64), baixado em tempo de execução de minecraft.net
**Issue de ajuda:** https://github.com/thianmatos/MeuAndroidNAS/issues/1

---

## 1. Objetivo

O Meu Android NAS já tinha um servidor Bedrock funcional via PocketMine-MP (Axolotl-PM): jogador entra, mods visuais MCPEDL funcionam, plugin próprio de mobs. A meta da frente BDS era o **vanilla oficial de verdade**: IA de mobs da Mojang, behavior packs, geração de mundo e redstone fiéis — rodando dentro do app, no próprio celular, sem computador.

## 2. O que funcionou: o BDS rodando dentro do app

Confirmado em aparelho real a partir de 11/12/2026:

- **Download em tempo de execução** (~100 MB) direto de minecraft.net, nunca embutido no APK (EULA da Mojang).
- Execução via **box64 + glibc 2.44 do Termux**, invocando o loader glibc diretamente com `--library-path` e shim via `LD_PRELOAD`, contornando o launcher bionilux.
- `targetSdk 28` para evitar bloqueio de seccomp em syscalls do convidado.
- Mundo vanilla criado, Survival, dificuldade normal, console imprimindo `Accepting clients` e `Signed in to signaling service successfully`.
- O cliente na mesma LAN alcançava a sinalização: `POST /v1/join` chegava ao BDS com a oferta SDP do cliente, incluindo candidatos host IPv4 e IPv6.

Ou seja: **o servidor subia e conversava; o que nunca completou foi a entrada do jogador.**

Nas versões publicadas, o botão do servidor oficial ficou travado atrás de uma placa "Novidade sendo trabalhada", com botão de limpar os dados do BDS (~250 MB). Os testes aconteceram em builds não publicadas (v6.82–v7.09, cerca de 20 builds, ~10 hipóteses distintas).

## 3. A mudança de transporte: RakNet morreu, NetherNet é o único caminho

Descoberta central da pesquisa (12/12/2026):

| Versão | Mudança |
|---|---|
| 1.26.50 | NetherNet vira o transporte padrão |
| 1.26.60 | RakNet removido do cliente e do BDS |
| 1.26.70 | Propriedades `transport` e `server-portv6` removidas; surge `server-public-ip` |

Consequências confirmadas em teste:

- `transport=raknet` é **ignorado** na 1.26.70.3: nenhum socket UDP RakNet é aberto; o cliente continua falando NetherNet/HTTP. Não é erro de configuração — o RakNet não existe mais nessa versão.
- O plano original de "proxy NetherNet nativo na frente + BDS RakNet em loopback atrás" deixou de ser viável. Proxies modernos fazem **NetherNet duplo**: terminam a conexão do jogador e discam o BDS como cliente NetherNet, com login offline forjado atrás.
- A sinalização NetherNet é **ICE completo, sem canal trickle**: um único `POST /v1/join` por tentativa, e a resposta precisa já trazer os candidatos. Não há segunda chance de enviar candidato depois.
- `m=application 9` e `c=IN IP4 0.0.0.0` na resposta SDP são placeholders normais do padrão; o endereço real vai nas linhas `a=candidate:... typ host/srflx`. A própria Mojang recomenda, na documentação do NetherNet, **injetar um candidato** quando o servidor não consegue gerar o seu.

## 4. A evidência principal: respostas SDP com zero candidatos

Em 12/12/2026, um proxy Java de diagnóstico entre o cliente e o BDS registrou a resposta SDP completa do servidor. Ela trazia `ice-ufrag`, `ice-pwd`, fingerprint, `a=setup:active`, `a=ice-options:trickle` — e **zero linhas `a=candidate`**.

Leitura: o BDS sabia o próprio IP (via shim, ver §6), mas não gerava/publicava nenhum candidato ICE. Sem candidato, o cliente não tem para onde mandar os checks UDP e desiste (erro "Door" / "Você não foi convidado a jogar neste servidor").

Experimentos derivados dessa evidência:

- **Injeção de candidato no proxy** (reescrever porta 9 → porta do pool, `c=0.0.0.0` → IP LAN, injetar candidato host, corrigir Content-Length): a sinalização passou a responder 200 rápido e a injeção agiu, mas os checks ICE nunca receberam resposta.
- **Sonda UDP** nas portas do pool (19142–19151): todas livres durante a tentativa — **o BDS nunca faz bind do socket ICE nessas portas**. Em BDS saudável, o bind UDP acontece sob demanda quando o jogador conecta; portas livres antes da entrada são normais. O anormal é o candidato zero.
- Em configurações posteriores (shim v5/v6, ver §6), o comportamento mudou para **stall de ~10 s por ciclo terminando em HTTP 504**, com o BDS criando o socket UDP mas nunca fazendo bind, connect ou send durante a espera — o filtro rejeita a interface antes de qualquer tráfego e aguarda um deadline interno.

## 5. A barreira do Android: enumeração de interfaces proibida

A família de causa raiz, confirmada por múltiplas evidências:

- `getifaddrs` real falha com **EACCES (errno 13)** para o processo convidado.
- O SELinux nega **`RTM_GETLINK`** (netlink) para `untrusted_app`; `/proc/net` também é restrito. É comportamento do **AOSP desde o Android 10**, não específico da Samsung/One UI.
- Analogia pública confirmada: RustDesk/WebRTC no Android 11+ sofre o mesmo — `RTM_GETLINK` negado faz a enumeração falhar inteira e gera zero candidatos host. A correção conhecida lá usa `RTM_GETADDR` + `if_indextoname` + `SIOCGIFFLAGS`.
- Análise estática do binário oficial 1.26.70.3 (12/12/2026, sem redistribuição): a string `/proc/net/route` **não existe** no binário (só `/proc/self/exe`, `/proc/cpuinfo`, `/proc/self/stat`) — a hipótese de filtro `IsDefaultRoute` lendo `/proc/net/route` foi rebaixada. Não há STUN/TURN embutido hardcoded. libwebrtc + NetherNet são estáticos; a enumeração passa por `getifaddrs` importado. Filtros conhecidos: IPv6 Wi-Fi desabilitado, interfaces de alto custo, link-local, candidatos TCP desabilitados.
- `enable-lan-visibility=true` é real (escuta UDP 7551 para descoberta LAN), mas **já é o padrão** — ligá-lo explicitamente não muda nada.

## 6. O shim: iterações v1–v6 e as lições

Um shim x86_64 via `LD_PRELOAD` respondia enumeração sinteticamente (lo + wlan0 com o IP LAN real):

- **v1:** `getifaddrs` sintético — nunca era chamado durante a entrada.
- **v2:** interceptação netlink — crash na inicialização (exit 139, SIGSEGV).
- **v3:** interceptação mínima com fallback syscall — estável; o BDS passou a enxergar `wlan0` com o IP correto, mas continuou gerando zero candidatos.
- **v4:** campos extras de interface (IFF_LOWER_UP, IFA_CACHEINFO, estatísticas) — sem mudança.
- **v5/v6:** logging de binds UDP usando só símbolos já interceptados + **ifindex real da wlan0 (53)** em vez do sintético (2). Resultado: o stall de ~10 s/504 apareceu. A/B posteriores descartaram dual-stack (`server-ip` vazio vs `0.0.0.0`) e porta única vs faixa — **o gatilho do stall entrou com as mudanças do shim v5/v6**. Hipótese (não confirmada): com ifindex real, o BDS tenta tocar a interface 53 via netlink, o Android nega, e ele espera o deadline; com ifindex sintético, desistia rápido e respondia vazio.
- **Lição dura:** adicionar **novas** interposições de símbolos libc (socket/bind/poll etc. além das existentes), mesmo passthrough, quebra a inicialização do BDS sob box64 no aparelho (SIGSEGV imediato, duas builds). Diagnóstico seguro = só símbolos já interceptados ou logging no lado Java.

O A/B final planejado (restaurar ifindex sintético 2 mantendo logging v6 + faixa de portas) não foi executado — o projeto pivotou antes (ver §9).

## 7. DNS privado: o stall de 12–14 segundos

Descoberta de 12/12/2026: com o **DNS privado do Android apontando para `dns.adguard.com`**, cada tentativa de entrada levava 12–14 s e terminava em 504. Ao desligar o DNS privado, o tempo de resposta caiu para **207 ms com 200 OK** e a injeção de candidato passou a agir.

Leitura: parte do "ICE gathering travado" era resolução DNS dentro do ambiente emulado (o `resolv.conf` do convidado apontava para caminhos inexistentes). Corrigir o DNS resolveu a lentidão da sinalização, mas não o candidato zero — são dois problemas separados.

## 8. Experimentos de configuração (todos em aparelho real)

| Experimento | Resultado |
|---|---|
| `enable-lan-visibility=true` | Já era padrão; sem efeito |
| `transport=raknet` + forwarder UDP | Ignorado; nenhum bind RakNet |
| `server-udp-ports` faixa 19142–19151 | Pool válido; BDS nunca faz bind |
| `server-udp-ports` porta única 19142 | Mesmo comportamento (A/B descarta porta única como causa) |
| `server-udp-ports` com prefixo de IP (mapeamento) | BDS avisa que prefixo é depreciado; nenhum candidato gerado |
| `server-public-ip=<IP LAN>` + mapeamento | Pior: 504 após 10–26 s (stall de validação externa srflx/STUN, hipótese) |
| `server-ip=0.0.0.0` vs vazio (dual-stack) | A/B descarta dual-stack como causa do stall |
| Fake `/proc/net/route` | Provavelmente nunca lido (string ausente do binário; sem redirect de /proc no preload) |
| Injeção de candidato SDP no proxy | Sinalização 200; checks ICE sem resposta |

Notas laterais confirmadas:

- O BDS **re-baixava ~100 MB a cada inicialização** porque os dados viviam no code cache do app (que o Android pode limpar). Em produção, isso precisa ir para armazenamento durável — risco real de perda de mundo.
- O listener TCP não usa SO_REUSEADDR: religar rápido na mesma porta pode falhar com EADDRINUSE.
- Se a porta TCP estiver ocupada, o BDS sobe **sem listener e sem erro** — só falta a linha `Accepting clients` (BDS-23133). A linha `Signed in to signaling service successfully` não prova listener local.
- Falha de ICE **não gera log nenhum** no console do BDS — padrão em todos os relatos públicos. A sequência saudável esperada é `Player connected` → `Player PartyIdUpdate` → `Player Spawned`, com entrada completa em ~1,7 s.

### Bugs públicos relacionados (Mojang)

- **BDS-23108** (Windows 11, BDS 1.26.51.1, fechado "Works As Intended"): citado em fóruns como "corrigido na 1.26.70.3" — a correção alegada **não foi confirmada** na fonte.
- **BDS-23120**: respostas SDP sem candidatos após churn de sessões com pool de porta única; só restart resolve. Sintomaticamente próximo do nosso caso; hipótese de pool/sessões não liberadas.
- **BDS-23127**: sem IPv4 não-loopback, o BDS responde sem candidatos — mesmo sintoma por outra causa.
- **BDS-23133**: porta TCP ocupada ⇒ sobe sem listener, silenciosamente.

Não encontramos **nenhum relato público crível** de BDS 26.60+ rodando em Android/Termux com jogador entrando via NetherNet, nem paste público de console completo de entrada bem-sucedida nas versões 1.26.51–1.26.70, nem precedente público de 504 na sinalização. Até onde sabemos, este caso é o primeiro documentado nesse estágio. Em contraste, **box64 em si não impede a entrada**: há relato de BDS 1.26.61.1/1.26.63.1 em Oracle ARM64 + box64 com entrada externa real após anunciar IP público — a diferença é o ambiente de rede (Linux de verdade vs Android).

### Experimento local controlado

Rodamos o BDS 1.26.70.3 oficial em Linux x86_64 (seis variantes de propriedades, com strace): ofertas SDP sem identidade Xbox real são rejeitadas com corpo `37` (IdentityNotAllowed) em 2–3 ms, **antes** de qualquer ICE gathering — inclusive com `online-mode=false`. Não forjamos identidade, então um SDP saudável nunca pôde ser observado localmente. Achados úteis: `server-ip` controla só o bind do listener TCP; `server-ip=<IP específico>` recusa loopback (cuidado com proxy para 127.0.0.1); nenhum socket UDP do pool existe na inicialização nem após POST rejeitado; nenhum AF_NETLINK nos traces locais.

### Rotas alternativas avaliadas

- **GameHub/Winlator/Mobox/FEX:** mesma linhagem Box64; nada contorna o SELinux `untrusted_app`. PRoot pode bind-montar /proc falso, mas não intercepta netlink nem muda SELinux.
- **Wine + BDS Windows** (`bedrock_server.exe` oficial existe): única rota que muda a camada de enumeração (`GetAdaptersAddresses` via ioctls permitidos ao app). Hipótese plausível, projeto pesado (Wine+Box64, centenas de MB, tradução dupla num aparelho de entrada), não provada.
- **Servidores de terceiros:** PocketMine/Axolotl funciona porque o transporte é **nativo arm64**. Dragonfly (Go) tem NetherNet nativo via go-nethernet (MIT) e compila para Android, mas sem mobs no núcleo. PowerNukkitX tem IA ampla, mas é Java pesado. Endstone/LeviLamina rodam sobre o BDS e herdam o problema.

## 9. O pivô: app como ponte para BDS em outra máquina

Em 12/12/2026, diante do custo, o desenho mudou: o app mantém NAS/Cam/PocketMine e a interface, e o BDS mora fora (Aternos, Oracle Always Free, VPS ou PC de amigo), com o app anunciando na LAN e controlando remotamente.

Descobertas da pesquisa e do protótipo:

- A descoberta LAN atual é **UDP 7551 criptografada** (o broadcast RakNet 19132 morreu na 26.60); sinalização HTTP na TCP 19132.
- O anúncio LAN **não aponta direto para terceiro** (não há campo de endereço): o app precisa ser um **mini-host NetherNet** que recebe o jogador e envia **Transfer** para o BDS remoto. Referência MIT testada em cliente/BDS 26.70: NetherNetProxy (Go).
- Hospedagem comparada: Oracle Always Free ARM64 (R$ 0, São Paulo, entrada externa com box64 já provada por terceiros; cartão de validação e risco de retomada por ociosidade), VPS em São Paulo pago via Pix, Aternos (grátis, Europa = latência, sem API; automação viola os termos — só manual), PC de amigo (CGNAT; playit.gg experimental para NetherNet, Tailscale bom para controle).
- Controle remoto recomendado: agente próprio leve em Go no servidor (dono do stdin do BDS, API REST/WebSocket com token, console ao vivo, backup com `save hold/query/resume`). Painéis prontos (Pterodactyl etc.) são excesso para um servidor só.

### Protótipo da ponte (builds v7.07–v7.09, não publicadas)

Servidor de teste: Aternos Bedrock 26.70.3 (`thianmatos.aternos.me:19132`), online e jogável pelo endereço direto.

1. **v7.07:** motor NetherNetProxy compilado para Android arm64 (8 MB) dentro do app; anunciava na LAN, mas não resolvia o nome do servidor externo: o resolver puro do Go lê `/etc/resolv.conf` (inexistente no Android) e cai para `[::1]:53` → `connection refused`.
2. **v7.08:** o lado Java resolve o hostname pelo DNS do Android a cada ligação e entrega o IP literal ao motor. Resultado: `world announced` com nível/versão do Aternos, e o cliente **viu o servidor em Jogos LAN e enviou CONNECTREQUEST** — duas vezes. A negociação falhou em `list network interfaces: netlinkrib: permission denied`: o mesmo bloqueio netlink do Android, agora no ICE-lite em Go.
3. **v7.09:** patch no motor para aceitar `localIP` de configuração (IP local detectado pelo Java) e montar o candidato host sem enumerar interfaces. Build pronta; o teste final de Transfer não foi concluído porque o projeto decidiu encerrar as tentativas (ver §10).

## 10. Decisão final (12/12/2026)

Christian decidiu: **nenhum outro projeto de Mine; só o que deu certo.** As tentativas BDS e ponte foram removidas em definitivo do app na **v7.10** (40 MB, contra 107 MB da build de teste da ponte): código do servidor oficial, placa, bibliotecas de emulação (box64/bionilux/glibc/shim) e cartão da ponte fora; NAS + Cam/NVR + PocketMine restaurados completos, com textos revisados, botões Ligando/Desligando e Copiar console. Dados do usuário (mundo, mods, câmeras, configurações) preservados na instalação por cima.

Este documento e a issue #1 permanecem como registro para a comunidade.

## 11. O que continua aberto para quem quiser continuar

- Qual filtro exato do libwebrtc/NetherNet descarta a interface sintética (versão exata do libwebrtc não identificada).
- Captura de um SDP saudável completo de BDS 1.26.70 (exige identidade Xbox real).
- A/B do ifindex sintético 2 vs real 53, isolado, com logging.
- Interceptação de `open/openat` de `/proc/net/*` em preload arm64 do hospedeiro.
- Rota Wine + BDS Windows em aparelho real (validar primeiro via Winlator/GameNative antes de embutir).
- Concluir o teste da ponte v7.09 (Transfer para BDS externo) — o caminho mais curto para vanilla de verdade com este app como porta de entrada.
- Troca de núcleo PocketMine → VanillaMine quando houver build 26.70 (IA de mobs + spawn natural + redstone no core; em 12/12/2026 ainda era 26.60, work in progress).

## 12. Créditos e licenças

- BDS é da Mojang/Microsoft; nunca redistribuído aqui — download em tempo de execução de minecraft.net, sob a EULA da Mojang. A análise do binário foi estática/local, sem redistribuição.
- box64 e bionilux: MIT. glibc: LGPL. PocketMine-MP/Axolotl-PM: LGPL-3.0. go-nethernet/gophertunnel/NetherNetProxy: MIT (créditos mantidos no app durante o protótipo). libdatachannel/libjuice: MPL-2.0.
- Pesquisa e builds: Christian (@thianmatos) com assistência de IA, testando em aparelhos reais, uma variável por vez nas etapas finais.

---

*Documento gerado em 12/12/2026 a pedido do Christian, para preservar o trabalho e as barreiras encontradas. Fatos confirmados em aparelho estão descritos como confirmados; hipóteses estão marcadas como hipóteses.*
