# Nuvio Plus Mobile Android 1.1.0-beta.11 (169)

**[ZIP com o único APK ARM64 da entrega](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49322553373/artifacts/16790025365)** · [Execução](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49322553373) · [Código compilado](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/e587f98c3be77299605785fee2694bd6bb64d855) · [Medições](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49322553373/artifacts/16790025326) · [Matriz do MPV](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49322553373/artifacts/16774314347) · [Configurações](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49322553373/artifacts/16790265256)

**Distribuição experimental.** Compilação e integridade aprovadas. Aceitação técnica parcial. O teste longo registrou uma leitura de áudio indisponível no final. As cinco perdas de posição da primeira candidata foram corrigidas na repetição.

### Instalação e identificação

Extraia `nuvio-mobile-full-optimized-arm64-teste.apk`. **Nuvio Plus Mobile Teste • Beta 11** instala ao lado da beta.10. Mantenha a edição em uso e os seus dados. Configure login, perfil, add-ons, DNS e player na nova instalação. A chave temporária desta edição não garante atualizações futuras sobre o mesmo pacote.

| Verificação | Resultado |
|---|---|
| Identificação | `com.nuvio.plus.performance.beta11`, FullBenchmark 1.1.0-beta.11 (169), SDK mínimo 24, somente arm64-v8a |
| APK | 68.302.734 bytes, +17.852 sobre a beta.10. SHA-256 `35bc30121a09bbe31ed084e7196a99a9197f22eea5c37633e94666c8a4be74c5` |
| ZIP | 61.643.212 bytes, +18.139. SHA-256 `c285cb69e71f51273fe5ee94a60bd973c1f7f20d98f9badfb4257980c118187d`. Retenção de 30 dias, até 13/01/2027 às 17:33:49 UTC |
| Certificado SHA-256 | `a035a39bfefe3dded0cb3137e08312f9846bcf3e33f27a6c5d26658ab586b5b7` |
| Controles | Baixados os artefatos 16749769568, 16751800032 e 16746596560 da [beta.10](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49274850488), conferidos os três hashes do workflow. APK `8b1a16da1239fa8d64fd8d76858cdeeb526298c79a83cce878bd8dde593e7ddd`, certificado `12165e7b5dd59c69f5d99e0622fa651a2732d4105709461cfb3e38ad374c5b28`. Não havia assinatura de atualização comprovada |
| Isolamento | API 36, UID 10220 da beta.10 e 10221 da beta.11. Principal e betas 7–9 com UIDs 10216–10219. Abertura, preferência de DNS e marcador sintético com perfil, add-on, progresso e velocidade preservados nas referências. Sem migração de conta real. Autoridade FileProvider própria e atividade de teste privada e desativada |
| Integridade | apksigner, zipalign, CRC, manifesto, R8, Baseline Profile, sem depuração, atualizador interno desativado e sem REQUEST_INSTALL_PACKAGES. Inspeção de assets, duplicatas e arquivos aninhados. As 23 bibliotecas ELF64 AArch64 coincidiram com o [inventário](../.github/scripts/arm64-native-beta8.json) e o apêndice. Alinhamento estático de 16 KiB. Execução em páginas de 4 KiB apenas |

**14/12/2026, UTC.** Execução de 15:30:36 a 17:34:17 (2 h 03 min 41 s). [Full ARM64](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49322553373/job/151769546854) de 15:30:39 a 17:34:17 (2 h 03 min 38 s). [Instrumentação x86_64](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49322553373/job/151769545907) de 15:30:39 a 15:49:24 (18 min 45 s). [Releitura independente](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49349531626/job/151866676127) de 17:35:18 a 17:35:34 (16 s). ZIP original baixado, uma entrada, SHA-256 do APK extraído igual ao instalado. Etapas posteriores em `1a203c5a` e `7500ce34` só analisam os laudos.

## Escopo e rastreabilidade

A branch `android-dns-network-recovery` partiu de [a374c193](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/a374c1939561ee26522c0c48685ef68590d84e3c), incluindo as auditorias posteriores à [beta.10 compilada](beta10-arm64.md) em `f63143359c99eaada641b750dd525451481423f1`. Nenhuma alteração de TV, serviço externo, dependência nativa ou endpoint de provedor.

| Revisão | Conteúdo |
|---|---|
| f539ee0b | Associação e encerramento da superfície, fila nativa, monitor do MPV e ensaio repetido |
| fca7ff4f | Recuperação por incidente e preservação do primeiro erro |
| e3338079 | Transporte HTTP por sessão para playlists e transições pela tela de produção |
| d4ce33f6 | Amostras HEVC, retomada persistida, passagem por 04:07 e captura visual |
| f2255c47 | Controles da beta.10, versão independente e avaliação do CI |
| 0ebab39a | Tentativa anterior à URL P2P e triagem por metadados de legenda |
| 37a324d3 | [Primeira candidata](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/37a324d3e012893197fa2ffbf4ffa867e5afe98f) com as repetições de início imediato |
| 4e244440 | Contrato do add-on e leitura das medições |
| 2a6fe833 | Provedor Android de documentos de teste e rotação, apenas na instrumentação e em Debug |

## Origem do travamento do libmpv

Na beta.10 histórica, passaram 7/10, 7/10 e 10/10. A [reprodução de controle](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49298017656/job/151682522486) também falhou em início imediato. Incluindo o teste original foram 10/11, 9/11 e 10/11. Houve uma falha com faixa desmarcada na primeira, sem legenda e ASS na segunda, ASS na terceira. Em 4/12 aberturas imediatas, as últimas duas ou três leituras ainda indicavam saída ausente, arquivo não carregado e pausa desativada. Não houve evidência de bloqueio da fila. A falha precedia a atuação do monitor de três segundos. A aceleração do relógio virtual em Compose é uma hipótese, sem prova de causa única.

O código antigo deixava o sinal de prontidão concluído após a perda da superfície. O novo acompanha o objeto vigente e a saída efetivamente associada na fila serial do MPV, invalida o vínculo no descarte, ignora observadores antigos e interrompe a espera na liberação. O monitor usa tempo real, continua depois dos primeiros 500 ms e pode trocar a saída uma vez por carga se a posição ou o contador de vídeo parar. O contador é indireto. A seleção de legenda, a pausa inicial e a saída global continuam sob controle do usuário. O ensaio original de relógio ainda exige avanço de 500 ms.

| Rodada | Ambiente | Evidência |
|---|---|---|
| [Intermediária](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49298384575/job/151683821056) | FullDebug x86_64 | 3 × 11 e 7 × 4, sem falhas. Primeira legenda em 1.875, 2.041 e 2.000 ms e remoção. |
| [Primeira candidata](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49300252623/job/151690375203) | FullDebug Android 16 x86_64, páginas de 4 KiB | [61/61](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49300252623/artifacts/16761545221), incluindo 10/10 em cada início imediato sem faixa, desligada, SRT e ASS. SRT aos 2.000 ms em todas, relógio de áudio em 1.993, 1.998 e 2.000 ms, com remoção. Mais três testes de estilo, segundo plano, busca e recriação da superfície passaram. |

## Limites do transporte e da recuperação

- Em **Configurações → Reprodução → Player**, habilite **Trocar de motor automaticamente em erro de reprodução**. Para trocar durante o vídeo, use o controle com duas setas, escolha libmpv ou ExoPlayer e confirme. Uma escolha manual impede o retorno automático naquela fonte. O botão depende de controlador pronto e de rota compatível. A seleção automática de motor preserva a prioridade de HDR e Dolby Vision.
- Uma tentativa automática por incidente, no máximo três na mesma fonte. O novo motor precisa avançar por pelo menos 15 s em posição, áudio e vídeo. O cálculo usa o menor avanço entre posição e tempo monotônico em cada intervalo. Pausa, carregamento, falta de progresso, busca descontínua e amostra antiga impedem o rearmamento. O tratamento de manifesto e a renovação de URL têm limites independentes.
- A ponte HTTP fica em 127.0.0.1 e atribui identificadores aleatórios a recursos cadastrados da sessão. O leitor local só pode solicitar o recurso e um intervalo de bytes. As conexões externas usam OkHttp, DNS selecionado, permissões e validação TLS do aplicativo. O leitor reavalia o corpo, inclusive sem extensão ou com MIME incorreto. As referências relativas usam a URL final. A ponte limita o manifesto a 1 MiB, seis trabalhadores e 8.192 recursos simultâneos com descarte dos filhos menos recentes. O fechamento cancela chamadas e invalida os identificadores.
- HLS cobre listas filhas, mapa, faixas alternativas, chaves de identidade AES-128 e recursos por intervalo. Não há suporte geral a DRM, SAMPLE-AES, variáveis, direcionamento de conteúdo ou todas as extensões de baixa latência. DASH usa o índice Media3 para expor fMP4 como playlists locais. Exige período único, até 32 representações de áudio e vídeo, inicialização e janela indexada de até 4.096 segmentos. Atualizações reabrem o MPD. Repetição negativa na linha do tempo, períodos múltiplos, legendas DASH embutidas e mídia protegida estão fora desse caminho. Se a ponte recusar a lista, use ExoPlayer. Não há garantia de retorno automático quando o usuário já forçou a troca.
- **Sempre permitir** é o padrão desta instalação. Permissões salvas, Bloquear, Perguntar, cancelamento e revogação são respeitados. HTTP sem TLS pode ser lido ou alterado na rede. O DNS Cloudflare não cifra o vídeo. A ponte interna não encaminha tráfego por VPN ou servidor intermediário externo.
- Manifesto local, RTSP/TCP e leitor especial de chunks ficam no Media3. Um torrent deve pertencer à sessão ativa. Um descritor exige permissão de leitura. URLs aceitas só pelo leitor nativo e players externos seguem as limitações e a rede desses leitores.

## Como interpretar as medidas

O erro 4001 corresponde à inicialização do decoder, 4003 à decodificação, 4004 à capacidade excedida e 4005 ao formato sem suporte. O indicador de capacidade do renderizador é um campo separado. Foram conferidos o [código Media3 1.8.0](https://github.com/androidx/media/blob/1.8.0/libraries/common/src/main/java/androidx/media3/common/PlaybackException.java) e a [documentação das propriedades MPV](https://github.com/mpv-player/mpv/blob/master/DOCS/man/input.rst). A versão 0.2.1 identifica a integração Android. O manual on-line pode divergir da revisão nativa embarcada.

As amostras próprias usam vídeo de teste repetido, marcador visual e pulsos sonoros. O teste captura apenas resumos do centro da tela, a partir de 18 s e depois a cada 30 s. Imagens diferentes dão evidência de apresentação. O número estimado de quadro, descartes e relógio de áudio não medem a porcentagem de quadros apresentados, sincronia física nem som no alto-falante. A diferença entre posição e relógio de áudio também não mede a latência da saída. Os tempos de observação após troca são limites de amostragem. O instante do erro é relativo à tentativa do motor, com origem distinta do tempo da tela.

A aceitação separa reprodução direta, falha isolada e troca efetiva. Para a troca, o teste exige erro Media3, mesmo identificador de sessão, mesmo vídeo, libmpv, retorno a até 2 s do ponto, 1920 × 1080 e progresso dos dois contadores. O fluxo de ensaio é privado, desativado no manifesto e habilitado explicitamente pelo emulador. A escolha de software nesse ensaio se limita à sessão. Não houve redução deliberada de qualidade nem troca geral de renderizador.

## Ensaios de host e regressões

A execução local ampliada de `:composeApp:testAndroidHostTest` Full terminou em 3 min 49 s. Nos XML de 401 suítes foram 2.870 testes, zero falhas, erros ou ignorados. A comparação por classe e método com a lista da beta.10 conservou os 2.856 nomes. Houve 14 adições, duas de incidente, duas de relógio, uma de transporte, três de diagnóstico/metadados, três de contrato do provedor e três de manifestos. Dois testes existentes também receberam novas verificações. Isso mede casos executados, sem estimativa de cobertura de linhas. Os seis últimos casos de host foram adicionados após a compilação. `74f7f28a` amplia os ensaios e a leitura das amostras, sem alterar o binário.

- O teste de duas origens seguiu 307 até a lista mestre e voltou à origem da chave. Mapa, descontinuidade, intervalo e segmento conservaram a base final. No teste A → C → B → E → A, os filhos foram reavaliados com MIME incorreto. Somente A recebeu Cookie, Authorization e X-Token. O mesmo endereço voltou a responder com bytes progressivos. Após a revogação não houve nova requisição ao servidor. Essa simulação de corpos não exercita todas as mudanças reais de codec no decoder.
- O MPD dinâmico sem extensão e com MIME genérico foi relido pela mesma representação. A sequência mudou de 15 para 16 e o fragmento 17 foi obtido. Esse ensaio valida o transporte em Robolectric. A reprodução ao vivo completa de DASH dinâmico no MPV requer outro ensaio.
- O cliente do próprio add-on lidou com 304 com e sem representação válida, recusou 401/403/404/410/429/503 com Retry-After e descartou a resposta cancelada. A renovação recusou URL repetida ou alterada só no fragmento. Não se usaram contas ou URLs de BestCine, Premium, Torrentio, TorBox, SubMaker ou ElfHosted.
- A regressão de avaliação separa controles antigos do marco de 2.600 ms, rejeita tentativas faltantes, duplicadas, incompletas ou vencidas e exige vínculo entre os motores. Um retorno direto não aprova troca. Uma execução do Actions com sucesso pode fornecer um APK experimental com casos funcionais pendentes.

### Rodadas adicionais no emulador x86_64

Na [primeira execução complementar](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49311600866/job/151730371528) passaram as 61 células. A concessão de leitura do novo provedor de teste falhou com `SecurityException` na abertura direta pelo Android, antes da reprodução. O commit `5f5d1cbc` tornou o provedor independente do classloader do aplicativo, declarou a visibilidade de pacote e exigiu confirmação da concessão. A política do player permaneceu intacta.

Na [repetição](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49315569011/job/151744556411) passaram leitura de documento com outra identidade de aplicativo, reprodução MPV, pausa, busca a 10 s, rotação ainda pausada, retomada além de 12 s, revogação e recusa da reabertura. As 61 células e os outros três ensaios passaram. Na ordem inicialização, criação de superfície, associação, carga e arquivo carregado, as medianas foram 3, 89, 151, 374 e 401 ms, máximos 8, 243, 467, 707 e 749 ms, desde a construção da saída. Nenhum registro de fila bloqueada ou de saída alternativa ativa. Não é uma medição física desde o toque até o primeiro pixel. A primeira legenda original apareceu a 2.000 ms, com áudio em 1.996, 1.989 e 1.998 ms, e desapareceu nas três tentativas.

## Primeira candidata retida

[Execução 49300252623](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49300252623), de 13:43:45 a 15:27:26 UTC. Compilação, 2.864 testes de host e abertura passaram. A etapa 47, `Download uploaded optimized Full APK`, falhou depois do envio. O acesso direto aos logs do armazenamento do Actions foi recusado neste ambiente. A [auditoria separada](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49322152862) confirmou o ZIP e o mesmo SHA-256 no APK instalado. A revisão `4f5c4a1d` usa a API de artefatos, confere o digest, limita as tentativas e agrupa medições dentro do limite de anotações.

Em `37a324d3` passaram as 40 aberturas imediatas ARM64 traduzidas e as quatro trocas de ida e volta. O segundo incidente após 21.125 ms de avanço também recuperou. Os dois casos Media3 isolados de Main 10 falharam com 4003. O teste integrado encontrou cinco perdas de ponto na troca. H150 com Range e torrent e L150 com progresso salvo, torrent e E-AC-3 avançaram desde o início, sem chegar ao alvo dentro de 45 s. H150 local e com redirecionamento, L150 com busca e com redirecionamento passaram. L150 local passou por 04:07 sem busca e avançou a 1.433.309 ms, com zero períodos de posição parada ou contadores ausentes. O teste marcou falha porque só procurou a tentativa original ao fim do vídeo, após os 15 min de retenção.

- `ccad5268` aguarda a abertura do arquivo no controlador MPV vigente antes de consumir a busca. Enquanto o Media3 abre o arquivo sem apresentar quadro, o relógio inicial não deve sobrescrever o progresso solicitado.
- `e587f98c` registra no ensaio o vínculo assim que vê as duas tentativas. A retenção do diagnóstico do usuário permanece em 15 min. Acrescenta injeção no ponto de decisão do player antes do primeiro quadro e depois de 04:07, no mesmo arquivo AVC de controle.
- `1a203c5a` permite reavaliar o laudo da revisão compilada e exclui contadores indisponíveis do desvio de relógio. Alteração restrita à auditoria.

## Resultado da revisão entregue e587f98c

**Aceitação técnica parcial.** A avaliação estrita retornou `INCOMPLETE / FAILED ['tierLocal', 'functional failure']`. A segunda expressão agrega a mesma falha. A [verificação das amostras](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49349706102/job/151867266807) às 17:36:05–17:36:18 UTC confirmou um único par de leituras sem avanço simultâneo nos três contadores, o último. A verificação conservou os critérios originais.

A compilação final executou **2.871 testes Android Host Full, zero falhas, erros ou ignorados**. Em relação aos 2.870 já conferidos, o novo teste protege a posição salva quando o primeiro decoder reconhece o pedido de início e ainda não entregou um quadro. O histórico abaixo diferencia as execuções.

### Abertura e legendas

- FullDebug x86_64, Android 16, 4 KiB. Três rodadas completas de 11/11, mais sete rodadas de 4/4, processos novos. Em 61/61 passaram 40 inícios imediatos. Os três testes de estilo e superfície e o ensaio de documento e rotação também passaram. Mediana/máximo em ms desde a construção da saída para inicializar 3/5, criar 86/169, associar 147/406, carregar 363/569 e confirmar arquivo 384/584. Nenhum bloqueio registrado na fila nem saída alternativa observada. Primeira legenda em 2.000 ms nas três rodadas e áudio em 1.994, 1.979 e 1.988 ms, com remoção do texto.
- FullBenchmark ARM64 traduzido por libndk_translation em Android 16 x86_64, 4 KiB. Dez aberturas por condição, 40/40 passaram. Uma por condição passou de 60 s, as outras exigiram ao menos 5,7 s. Posição/áudio nos quatro ensaios longos em ms, sem legendas 60.647/60.640, desmarcada 60.688/60.667, SRT 60.897/60.886 e ASS 60.730/60.698. Zero amostras de parada e nenhum vazamento de texto detectado na camada monitorada.
- Em dez SRT, “First caption” apareceu entre 1.750 e 2.041 ms (mediana 1.791), com diferença absoluta para o relógio de áudio de 1 a 38 ms (mediana 13). Confirmou-se a remoção. Os casos independentes pausado/imediato observaram 1.750/1.791 ms e remoção. Em ASS foi verificada seleção e continuidade. O texto nativo ASS e seu sincronismo visual não tiveram confirmação óptica. Falta distinguir foco de áudio, pausa interna e suspensão em todas as condições físicas.

### Vídeo Main 10

Os arquivos são próprios, MKV SDR 1920 × 1080, 24 fps. No original H150 da beta.10, o hash `4fea222365ca81bbdf71915be7f8dab44ec4103a3dd6489d937b28154463c633` identifica uma mídia que não estava armazenada nos artefatos. A receita foi mantida. A reconstrução é identificada abaixo. As quatro rotas de cada ensaio usam o mesmo arquivo. O byte a byte entre execuções históricas não foi demonstrado.

| Mídia final | Duração | SHA-256 |
|---|---:|---|
| H150.90 AAC/SRT reconstruída | 555,236 s | `a0a0a327d7beb31ddac3e46035c3050d716c4558d26729d00d8ba5609a607ace` |
| L150.90 AAC/SRT | 1.434,183 s | `44fb318dd3f3b2bdedd3c9e1d53f0a93c35f585aa29c330752613266be222298` |
| L150.90 E-AC-3/ASS | 1.434,204 s | `7eb4c3300d96009669dbd5432ebdc57fb07cd8bb63ca9d60c150c27087bf1c53` |

O x265 gerou Main Tier com `high-tier=0`. ffprobe verificou Main 10, yuv420p10le e nível 150. O cabeçalho HEVC mostrou tier 0 e nível 150. O Android leu `hvc1.2.4.L150.90`, suporte 3. O Media3 isolado falhou em H150 com 4003 nas duas versões, em 247.000 ms local e em 0 ms por Range. AVC, HEVC 8 bits e AVC/E-AC-3 passaram tanto localmente como por Range. A tentativa original com outro AVC não identifica o episódio HEVC.

Cada linha abaixo teve erro 4003 natural, vínculo de sessão confirmado e mudança para libmpv. Tempos em ms. “Troca” é a primeira observação do MPV desde o início do ensaio. “A/V” é o primeiro par de leituras com avanço simultâneo. No ensaio de busca também inclui o tempo antes da busca. A duração da perda efetiva de imagem ou som não é diretamente observável.

| Mídia e percurso | Erro na tentativa | Troca | A/V | Posição inicial verificada → última | Resultado |
|---|---:|---:|---:|---|---|
| H local | 185 | 1.250 | 6.571 | 247.022 → 548.988 | Passou |
| H Range | 844 | 2.768 | 11.262 | 247.106 → 549.405 | Passou |
| H redirecionamento HTTPS | 1.833 | 4.888 | 14.526 | 247.147 → 549.488 | Passou |
| H Engine P2P | 365 | 4.708 | 11.585 | 247.022 → 548.238 | Passou |
| L desde zero | 182 | 970 | 6.091 | 41 → 1.434.141 | Parcial, última leitura sem áudio |
| L Range, busca pela ação do player | 821 | 2.730 | 8.615 | 247.938 → 251.396 | Passou, alvo 247.000 |
| L retomada do repositório após encerrar o processo | 903 | 3.010 | 10.910 | 251.396 → 315.546 | Passou, alvo salvo 251.396 |
| L Engine P2P | 361 | 3.926 | 10.028 | 247.022 → 549.155 | Passou |
| L redirecionamento HTTPS | 1.819 | 4.893 | 14.025 | 247.022 → 549.613 | Passou |
| L E-AC-3/ASS Range | 1.543 | 4.089 | 11.976 | 247.022 → 311.340 | Passou |

O teste local de 23:54 avançou naturalmente de 245.272 para 248.896 ms, com áudio em 245.236 e 248.876 e quadros estimados 5.886 e 5.973. Já havia ocorrido a troca na abertura. Não se reproduziu uma falha natural exatamente em 04:07. Foram 404 amostras, intervalo máximo de 3.693 ms, zero paradas de posição. Na penúltima leitura, vídeo em 1.431.018, áudio em 1.431.005 e contador 34.344. Na última, posição em 1.434.141, contador 34.419, buffer zero e áudio indisponível (-1), 42 ms antes da duração do arquivo. A medição não permite concluir se o fim foi audível. O vínculo foi observado em 2.491 ms. Houve 38 imagens centrais distintas em 47 capturas e 481 descartes acumulados no arquivo completo.

### Descartes e apresentação

Contadores acumulados aproximados a cada minuto entre 04:07 e 09:07, extraídos da amostra mais próxima. A coluna “fim” usa a última leitura da janela. O controle local L já estava em andamento quando entrou na janela. Para esse percurso a diferença foi 51. Nas quatro rotas H, dez capturas centrais distintas em dez por rota, intervalo máximo entre amostras dos contadores de 3.638 ms. No P2P L, 10/10 capturas distintas e intervalo máximo de 3.653 ms.

| Rota | Sequência aproximada em 5 min | Fim | Beta.10 H | Diferença H | Mediana do buffer em ms | Mediana do desvio posição/áudio em ms |
|---|---|---:|---:|---:|---:|---:|
| H local | 0, 9, 54, 108, 149, 157 | 157 | 2.828 | −2.671 | 1.496,5 | 13,5 |
| H Range | 0, 40, 54, 77, 104, 123 | 123 | 2.936 | −2.813 | 153.190 | 13 |
| H redirecionado | 0, 53, 88, 101, 127, 153 | 156 | 2.840 | −2.684 | 152.878 | 11 |
| H P2P | 0, 47, 56, 61, 66, 71 | 71 | 2.691 | −2.620 | 153.576,5 | 13 |
| L local | 44, 55, 64, 71, 81, 95 | 95 | — | — | 1.494 | 14 |
| L redirecionado | 0, 73, 94, 120, 130, 165 | 165 | — | — | 293.418,5 | 13 |
| L P2P | 0, 120, 158, 188, 227, 275 | 276 | — | — | 293.446 | 14,5 |

Há menos descartes nestas execuções. Hosts de CI, tradução, software, cópias, sincronização e renderização podem influir. Não se isolou o custo de cada etapa, nem se demonstrou ganho causal ou geral. A matriz curta inclui vídeo por hardware solicitado e saída GPU alternativa. Falta comparar decoders físicos no mesmo arquivo Main 10. O ensaio P2P usou Nuvio Engine, torrent privado com dois arquivos, índice 1 e fonte HTTP de peças com atraso inicial e no meio. Rota e índice permaneceram constantes. A telemetria de bytes coletou apenas dois registros iniciais zerados e não permite excluir downloads redundantes. Faltam magnet, pares controlados, cancelamento e troca de episódio completos. Não se usou debrid.

### Troca de motor e segundo incidente

No APK assinado, as ações do runtime da tela de produção fizeram ExoPlayer → libmpv → ExoPlayer, com avanço das duas trilhas em cada motor. Os intervalos observados em ms foram HLS VOD 3.201/3.084/3.158, DASH estático simples 3.080/3.208/3.043, HLS móvel 3.148/3.459/3.236 e TS progressivo sem tamanho 3.092/3.000/3.225. São provas curtas, sem garantia de permanência na janela após pausa longa. A troca manual bloqueou a automática. O controle manual por toque e o caso de ExoPlayer fixo utilizaram uma falha de formato separada. Automático chegou ao MPV com áudio selecionado. A matriz não percorreu cada modo em cada protocolo, nem confirmou troca automática em todos os manifestos ou restauração de HDR e Dolby Vision no hardware.

Em controle MP4, duas falhas sintéticas elegíveis produziram dois avanços de motor, após 3.087 e 21.042 ms de progresso, com mais 3.124 ms no ExoPlayer. No controle longo AVC houve injeção antes de observar quadro, nova falha após 247.147 ms de avanço no MPV, retorno a até 2 s do alvo e mais 60.589 ms no Media3. O teste chama o ponto de decisão do player. Não sintetiza individualmente os códigos nativos 4001, 4003, 4004 e 4005. Duplicatas foram recusadas. Host cobriu pausa, busca, buffering, callbacks de outro motor e esgotamento das três tentativas. A saída e mudança de identidade cancelam efeitos e sessões pelo ciclo de vida. Faltam prova acústica de saída única e roteiro integral de saída, mudança de episódio, perfil e fonte durante cada intervenção.

### Matriz TCL

| Item | Resultado observado e limites |
|---|---|
| 03 | Busca, retomada após processo, pausa, rotação e nova superfície passaram em cenários separados. Falta combinar velocidade, áudio, legenda e rotação no Moto. |
| 04 | Sempre permitir em instalação nova. Bloquear, Perguntar e Sempre permitir persistiram no APK. Aceite, cancelamento e revogação passaram. |
| 05 | Cadeia HTTP/HTTPS, Range, recursos tardios, áudio, AES e legenda no Media3. Zero vazamentos relatados na cadeia controlada. Cobertura específica do MPV acima. Não se esgotaram combinações de CDN e codec. |
| 05A | RTSP/TCP autenticado local em 1.675 ms de posição com vídeo e áudio. Documento concedido e revogado no MPV x86_64. Player externo usa rede própria. |
| 07 | 404 transitório em uma tentativa e 410 permanente limitado a uma recarga. Host cobriu 1002, segmento 404 fora da janela, pausa e caso VOD. |
| 08 | Dois 404 HLS recuperados na mesma sessão. Novos 60.235/60.243 ms com 1.443/1.444 quadros e 2.837/2.836 buffers de áudio. Em DASH, 60.228 ms com 1.444 quadros e 2.837 buffers. |
| 09 | Host cobriu clipe curto substituto, término legítimo e recuperação. Falta medir perda audível, troca real de rede, suspensão e recuperação por 60 s para cada tipo de erro tardio. |
| 11 | Os endereços IMDB_RATINGS_API_BASE_URL e IMDB_TAPFRAME_API_BASE_URL estão ausentes na compilação. Mantido o comportamento sem essas notas, sem inventar serviço. Busca, perfis, biblioteca e cache têm testes de host. Coil recuperou capa da memória no APK. |
| A11 | Contratos de revalidação e erros do provedor no host. A triagem de legendas usa metadados de episódio ou aviso explícito e preserva diálogo. Sem amostra real não há confirmação de substituição PT-BR, atraso ou avisos que chegam só como texto. Falta renovação ponta a ponta do add-on real. |
| C12 filtros | Três painéis com mídia ativa, posição 77.133 ms, uma tentativa. |
| C12 diagnóstico | Duas tentativas de live, agrupamento, reinício e limpeza no APK. Host validou saturação, expiração e descarte tardio. Rastreamento anterior à URL P2P revisado em código. Falta conferir cópia, troca de perfil, rotação e falhas precoces em todos os modos na interface. |

A base Cloudflare C18 e as atribuições ao Native Legacy foram mantidas. A suíte preserva cobertura de TTL/Age, invalidação de geração em rede simulada, diagnóstico nos dois modos e primeira resolução e falha por tentativa. As consultas sobrepostas conservaram os resultados esperados de 3 ms e 60 ms, sem revelar domínio ou token. Não se comprovou troca física de Wi-Fi e dados nos dois modos.

### Desempenho de abertura

No mesmo emulador, alternância beta.10 → beta.11 → beta.11 → beta.10. Cada célula tem 20 amostras. Frio reinicia o processo antes do launcher. O cronômetro do vídeo começa no ensaio de reprodução. O marco HLS de 2,6 s é observado por sondagem e inclui avanço de conteúdo. Zero falhas em 80. Primeiro quadro e primeiro áudio são eventos do player disponíveis só na candidata.

| Modo | Marco HLS em ms, mediana/p95/máximo | Primeiro quadro | Primeiro áudio | CPU em % de um núcleo, mediana/p95/máximo |
|---|---|---|---|---|
| 10 frio | 3.516/3.537/3.565 | indisponível | indisponível | 19,72/21,97/22,89 |
| 11 frio | 3.520/3.527/3.527 | 286,5/385/386 | 481/592/601 | 20,17/21,93/22,12 |
| 10 aquecido | 3.263/3.271/3.280 | indisponível | indisponível | 15,03/17,35/17,76 |
| 11 aquecido | 3.263/3.272/3.273 | 174,5/209/256 | 370/423/437 | 15,24/16,88/18,26 |

CPU calculada pela variação dos tempos de usuário e sistema em /proc, CLK_TCK e tempo monotônico. Memória em KiB por dumpsys meminfo.

| Modo | PSS mediana/p95/máximo | Java mediana/p95/máximo | Nativa mediana/p95/máximo |
|---|---|---|---|
| 10 frio | 116.243/119.145/120.498 | 30.912/31.916/32.392 | 22.942/23.712/23.784 |
| 11 frio | 116.710,5/117.836/118.027 | 31.214/31.736/31.928 | 23.102/23.648/23.692 |
| 10 aquecido | 108.741,5/125.964/129.382 | 19.014/22.540/26.948 | 22.804/23.296/23.316 |
| 11 aquecido | 112.060,5/133.048/139.061 | 18.816/22.828/32.900 | 22.498/23.068/23.316 |

A diferença das medianas foi +4 ms a frio e zero aquecida. Sem ganho geral demonstrado. O PSS aquecido mediano subiu 3.319 KiB. Não se comprovou toda a configuração de buffers solicitada, nem se executou comparação isolada de retomada de 3/5 s ou catálogo concorrente. Não houve ajuste dos padrões por esses resultados.

## Roteiro físico no Moto G34 5G

1. Com a beta.10 mantida, configure a beta.11. No mesmo arquivo autorizado, confirme HEVC Main 10, duração, resolução e idioma. Reproduza desde zero, observe 04:07, 09:07 e o áudio dos segundos finais. Faça uma busca e reabra pelo progresso salvo.
2. Use a troca de motor em fonte compatível. Teste pausa, velocidade, legenda PT-BR, áudio, rotação, segundo plano, volta e saída. Ouça se há som duplicado ou perda de sincronismo e confira fluidez, aquecimento e consumo.
3. Em live autorizada, alterne Wi-Fi e dados primeiro com DNS padrão e depois com Cloudflare, reiniciando o app após alterar o DNS. Observe a volta da imagem e do som por um minuto. Se reproduzir um erro, guarde o diagnóstico sem links, tokens ou identificadores privados.

Não houve execução em Moto G34, ARM64 físico ou páginas de 16 KiB. O episódio original e os serviços de terceiros continuam sem validação direta.
