# Nuvio Plus Mobile Android · acompanhamento da TCL C12

Branch `android-dns-network-recovery`. A referência de atualização é a execução [48812336607](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/48812336607), artefato 16538122436, revisão `6b862ff1`, pacote `com.nuvio.plus.performance`, versão 163. A assinatura pública esperada é `3a30bb528e2f69c0e8f3c83a0b3f586b2cc01ade0ff8669a9d10e54d3b63746f`.

## Entrega e instalação

O push nesta branch prepara **Nuvio Plus Mobile Teste**, `com.nuvio.plus.performance.teste`, Full otimizado 1.1.0-beta.7 (165), somente arm64-v8a. Extraia o APK do único ZIP de aplicativo. Ele tem dados próprios. A instalação original permanece no celular. Se o Android perguntar qual aplicativo deve abrir uma URL de autenticação, escolha aquele no qual iniciou a sessão.

A execução confere o SHA antes da compilação, R8, Baseline Profile, assinatura, alinhamento, ausência da permissão de instalação de pacotes e as bibliotecas nativas em relação à referência. O teste instala a referência no emulador, grava um marcador privado e a preferência do Cloudflare, instala a edição separada, abre os dois aplicativos e verifica os UIDs, o marcador, a preferência e o SHA-256 do arquivo instalado. Após a publicação, o workflow baixa e compara o conteúdo do ZIP. O teste de coexistência não transfere dados.

A opção manual `update_installed` exige a chave original e substituição bem-sucedida com `adb install -r`. A tentativa registrada na [execução de 94f73632](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/48889205997) retornou `INSTALL_FAILED_UPDATE_INCOMPATIBLE`. O teste separado independe dessa chave. Pode usar uma chave PKCS12 dedicada do Actions com alias `nuvio-arm64`, configurada pelos segredos `NUVIO_TEST_KEYSTORE_BASE64` e `NUVIO_TEST_KEYSTORE_PASSWORD`. Na ausência dela, a chave temporária expira com a máquina de compilação. Uma nova assinatura exige reinstalar somente a edição Teste, com perda dos dados locais dela.

## Reprodução e alcance

Em **Configurações → Reprodução → Compatibilidade HTTP da reprodução**, **Sempre permitir** é o padrão quando não há escolha gravada nos dois pacotes pessoais. HTTP pode expor mídia, parâmetros e dados de acesso à rede. **Bloquear** impede a passagem de HTTPS para HTTP. **Perguntar a cada reprodução** permite autorizar apenas a tentativa atual. Uma escolha salva tem precedência. A preferência não muda login, catálogo, DRM, DNS do Android ou o comportamento dos players externos.

### Conexões e limites das provas

A comparação com [NuvioMobile oficial em d0241f2b](https://github.com/NuvioMedia/NuvioMobile/tree/d0241f2b5651b0dfd00f497f03a7faa158ba72ca) confirmou a base Media3 1.8.0. O fork preserva a validação do certificado e do servidor. O MPV empacotado é o 0.2.1 da referência, enquanto a revisão oficial usa 0.2.2. As verificações abaixo se referem ao fork. Os resultados de cada execução constam nas anotações do job. Uma fábrica disponível não comprova decodificação.

| Caminho | Implementação e prova |
|---|---|
| Busca e renovação | `fetchPlaybackAddonStreamsResponse` e `FetchBridge` de execução do plug-in usam a política da busca. O módulo de configuração do plug-in é independente. `PlaybackHttpCompatibilityTest` testa POST → 303 → GET sem corpo ou credenciais em outra origem e rejeita configuração antiga. A autorização temporária do player não se estende ao add-on. |
| Media3 Full | `PlatformPlaybackDataSourceFactory` combina transporte OkHttp, cliente de chunks e roteamento de legendas. `MediaRedirects` limita os saltos por requisição e trata a origem por protocolo, host e porta. `chain` exercita 301, 302, 303, 307 e 308 na abertura e em segmentos, com retorno à origem, Location relativo, áudio HTTP absoluto, Range e legenda após o primeiro quadro. `late` usa HLS com chave AES. |
| Troca de representação | `formats` usa vídeo e áudio sintéticos. Passa por HLS com descontinuidade aos 2 s, DASH com segundo período aos 4 s, MP4 HTTP, MKV sem extensão, HLS, MP4 HTTPS, content via FileProvider, TS e HLS → MP4 sob a mesma URL. A troca remota usa `playReplacementSource`. Registra o tempo até primeiro quadro, avanço de áudio e pelo menos 1,2 s de progresso em cada etapa. Esse intervalo inclui a observação e não mede isoladamente o tempo sem imagem. A sonda de recuperação compara GET de até 8 KiB, MIME e caminho final. |
| Troca de conexão | O host testa invalidação, limite de recuperação e descarte de callbacks antigos. A troca de origem HTTP no emulador não simula uma operadora móvel. Falta Wi-Fi → dados móveis → Wi-Fi físico e confirmação de IPv6 no transporte. |
| MPV e Automático | Para HTTP/HTTPS, o modo Automático inicia pelo Media3, inclusive em anime. O MPV não expõe autorização por salto e mantém a restrição nativa de HTTP em uma mídia HTTPS. Cabeçalhos privados ficam fora das opções globais. O teste `native` usa um arquivo NUT local para provocar troca de motor após falha do leitor. O teste instrumentado de legenda local é independente. A escolha manual de motor permanece disponível. |
| RTSP/RTP e SmoothStreaming | A fábrica Media3 trata RTSP. No loopback usa RTP intercalado por TCP. No emulador o servidor MediaMTX usa autenticação sintética e uma fonte FFmpeg com áudio e vídeo. O teste exige recusa sem autenticação. RTP/UDP remoto, servidor real e reprodução SmoothStreaming exigem validação adicional. |
| Demais origens | P2P e Usenet utilizam seus mecanismos nativos, com URL de reprodução entregue ao player. Debrid resolve a URL antes da abertura. O Android entrega arquivos locais autorizados e encaminha players externos por Intent. As conexões posteriores do player externo e os protocolos nativos têm resolução própria. RTMP e variantes dependem da biblioteca nativa. A presença do nome de um protocolo na biblioteca não constitui teste de mídia. |

A edição de teste contém uma atividade de verificação privada e desativada. O workflow a habilita exclusivamente no emulador descartável para exercitar o mesmo APK baixável. O certificado de teste para localhost fica no emulador. O APK de teste não inclui essa autoridade nem substitui a configuração de TLS do aplicativo. A edição principal de distribuição não inclui a atividade.

## Matriz dos 11 pedidos

Os nomes abaixo permitem localizar a prova no código. Para o resultado do APK, consulte as anotações do job que compilou o SHA em questão. A coluna de limites distingue os testes automatizados dos testes com fontes e aparelhos reais.

| Item | Teste e comportamento observado em host | Limites e teste complementar |
|---|---|---|
| 03 | `PlaybackStallResumeTest`, `PlayerGestureOverlayTest` e `PlaybackTransportTest` cobrem posição, pausa, gestos e Range. | O emulador mede primeiro quadro, relógio do áudio e avanço após seek. Pendente medir sincronismo audiovisual no celular e repetir com a mesma fonte de *O Mandaloriano* e BestCine. |
| 04 | `PlaybackHttpCompatibilityTest` cobre bloqueio, aceite, escopo, gravação recusada, revisão e TLS. | A atividade interna usa os mesmos clientes e o mesmo player. A captura do menu é feita no app pelo UI Automator. |
| 05 | `Media3ControlledSourceTest` e `PlaybackTransportTest` verificam URI final, origem, redirecionamento, manifesto e recursos derivados. O fechamento da tentativa cancela corpos ativos. | O cenário `late` separa playlist de áudio, vídeo, segmentos, chave AES e legenda. A contagem no servidor identifica os recursos realmente solicitados. |
| 05A | `PlaybackSubtitleMimeTest`, `MpvStartupWatchdogPolicyTest` e filtro de cabeçalhos nativos. | `SubtitlePlaybackTest` e `MpvSurfaceTest` são instrumentados em FullDebug. O APK ARM64 mede as fábricas no minificado. Faltam transmissão RTSP autenticada com TCP, P2P, Usenet e redirecionamento nativo de ponta a ponta. |
| 07 | `Media3LiveRecoveryTest` verifica janela móvel com posição relativa constante, pausa, orçamento e reabertura. `PlaybackTransportTest` cobre fragmentação e cancelamento. | A mídia sintética da CI não representa a disponibilidade de uma live comercial. |
| 08 | `Media3ControlledSourceTest` usa parsers HLS e DASH do Media3. `CloudflareDnsNetworkCallbackTest` cobre suspensão, expiração e eventos atrasados. | Faltam rede física IPv6 e cenários de erro 404 em provedores reais. |
| 09 | `PlaybackContinuityTest`, `PlaybackStallResumeTest` e `MediaRetryAfterTest` verificam progresso, espera e limites. A capacidade de internet pode voltar sem troca de rede e sem invalidar cache DNS. | Pendente Wi-Fi sem acesso, reconexão e transição Wi-Fi/dados no aparelho. |
| 11 | `LivePlaybackTraceTest`, `EpisodeRatingsAlignmentTest`, `VodCacheSizingTest` e `CloudflareDnsDiagnosticTest` exercitam eventos, associação de episódios, memória e DNS. | O cenário Coil simula 404 e fallback. Não mede pouca RAM física nem disponibilidade dos provedores externos. |
| A11 | `PlayerSourceFallbackTest.liveReplacementUsesOnlyThePlayingAddonAndRejectsAnotherClipDuringCooldown` conecta timeline simulada, coordenador, repositório e HTTP local. Confirma uma consulta, troca, rejeição de evento antigo e bloqueio de outra consulta antes de 60 s. | O teste de live no emulador exercita uma troca de fonte separadamente. Ainda falta encadear a resposta de clipe HTTP 200, fim e renovação automática em uma transmissão real pelo listener. |
| C12 filtros | `LocalStreamFilterTest` e `StreamFiltersUiTest` cobrem filtros combinados, contagens, chegada tardia, vazio e mudança de episódio. | A CI monta as listas de produção com mídia em curso e mais de 100 opções. O teste usa dados sintéticos e troca de painel controlada. Não percorre a navegação completa de uma conta real. |
| C12 diagnóstico | `LivePlaybackTraceTest` verifica duas tentativas, pausa, rebuffer de 2 s, delta de quadros, áudio, encerramento, evento tardio e limites de 128 incidentes e 96 amostras em 150 intervalos. | A CI induz falta de buffer e reabre o processo. Tela cinza ou perda de som de um canal real continuam pendentes. |

## Auditoria adicional

1. Os três modos ficam no aparelho. Consentimento por tentativa não autoriza a busca de streams.
2. O teste `StreamSearchSessionsTest` rejeita respostas após Permitir → Bloquear → Permitir. A mesma revisão identifica cache e busca em andamento. Troca inválida com mídia remota em curso ainda requer prova de campo.
3. O cache de VOD fica separado das rotas adaptativas, locais e de loopback. Não se aplica ao RTSP. O caso de fábrica não representa uma sessão RTSP autenticada.
4. A sondagem é limitada a 8 KiB. Detecção de formato e aceitação pelo parser são etapas distintas. Não se habilita busca de entidades XML externas.
5. A janela móvel só rearma o orçamento com reprodução ativa. Posição do clipe curto não substitui a última posição reconhecida.
6. A renovação exige correspondência inequívoca. Uma diferença só de fragmento é descartada antes de pontuar candidatos. Falta comprovar todas as combinações de revalidação 304, recarga manual e last-link em campo.
7. O evento de validação da rede é independente da geração DNS. Espera de reconexão limitada a 20 s, com descarte da tentativa antiga e respeito a Retry-After. Endereços locais dispensam validação de internet.
8. O VOD longo mantém duração e posição legítimas durante o clipe substituto. O fim natural e um clipe originalmente curto permanecem válidos.
9. O controle flutuante considera a intenção de play durante buffering. Gestos rápidos e seleção de faixas em hardware ainda exigem teste no aparelho.
10. Classificação local usa metadados, preserva desconhecidos e separa legendas de áudio.
11. A seleção do usuário é independente da filtragem. Ainda falta instrumentar todos os contadores de prepare e release com o fluxo completo de episódios.
12. O diagnóstico ao vivo do Media3 mantém sessão por perfil. O painel por tentativa continua disponível no MPV. O registro de avanço do motor não comprova saída física.
13. O teste de DNS continua separado da reprodução. Registros AAAA obtidos por um servidor IPv4 não comprovam transporte IPv6.
14. O cartão e a pré-carga compartilham dimensões, escala e fallback no Coil. O desfoque é aplicado ao desenhar. A pré-carga se limita ao próximo cartão e fica desativada em aparelhos classificados como baixa RAM.
15. `EpisodeRatingFallbackTest` verifica coalescência, cache e limpeza com serviços simulados. O mapeamento por episódio mantém o fallback de metadados. O rótulo do add-on evita atribuir sua nota ao IMDb. A configuração de cada endpoint aparece apenas como presente ou ausente.
16. Não foram alterados allocator, RGB565, bitmaps de hardware, qualidade nem orçamento de RAM. Sem medições físicas que justifiquem uma nova opção. Controles de foco, pacote de TV e presets TCL/Multilaser são específicos da TV.
17. O atualizador oficial continua desativado. A política de telemetria e a identidade de instalação foram preservadas. A assinatura da versão instalada é obrigatória para atualizar por cima. A edição Teste possui outra identidade.

## Repetição interna

No workflow **PR Full Debug Build** dessa branch, habilitar `verify_arm64_internally` e `verify_playback` executa a suíte Full, testes instrumentados, mídia sintética e controle de assinatura. O nome histórico do workflow abrange o benchmark minificado. O APK de CI tem uma atividade privada e uma CA efêmera restrita a localhost, excluídas na distribuição. O servidor escuta somente no loopback do runner, acessível pelo emulador via `adb reverse`. A CI não publica esse APK, a chave da CA, o keystore ou os logs privados.

Para o teste de campo, registrar apenas temporada, episódio, nome exibido da fonte, modo escolhido, motor, tempo até o primeiro quadro e sinais de áudio e continuidade. Nunca registrar URL assinada, cookies, token ou senha.
