# Nuvio Plus Mobile · 1.1.0-beta.12 · Android Full ARM64

**[Baixar o ZIP com um único APK ARM64](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49661287291/artifacts/16948261119)** · [Execução final](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49661287291) · [Medições](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49661287291/artifacts/16946669953) · [Capturas originais](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49661287291/artifacts/16948146632) · [Matriz de apoio original](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49661287291/artifacts/16938186862)

**Instalação lado a lado, caminho B.** Entre no GitHub, baixe o ZIP, extraia o APK e abra-o no Android. O novo ícone será **Nuvio Plus Mobile Teste • Beta 12**. Mantenha a beta.11 instalada. O Android separa os dados por pacote. A nova edição começa com listas locais e medição vazias. Pode ser necessário configurar conta, add-ons, DNS e preferências de novo. Não houve migração de dados.

| Verificação | Resultado |
|---|---|
| Integridade | Aprovada. Mesmo arquivo assinado, instalado, aberto e baixado novamente. |
| Disponibilidade | ZIP autenticado no Actions. Expiração indicada para **15/01/2027 às 00:34:56 UTC**. |
| Aceitação funcional | **Experimental e parcial.** TV, notas por episódio e consumo presentes no mesmo binário. Persistem limitações de medição, de fluidez do HEVC por software e de telemetria no fim da mídia. Sem homologação em Moto G34 5G. |

## Identidade, assinatura e instalação

| Campo | Beta.12 | Controle beta.11 |
|---|---|---|
| Pacote | `com.nuvio.plus.performance.beta12` | `com.nuvio.plus.performance.beta11` |
| Versão | 1.1.0-beta.12 (170) | 1.1.0-beta.11 (169) |
| APK em bytes | 68.364.035 (+61.301) | 68.302.734 |
| ZIP em bytes | 61.699.982 (+56.770) | 61.643.212 |
| SHA-256 do APK | `5c228b7f3a09025e3121587a331f2470c6b8dca2e4a155a5bf57243a4addbe54` | `35bc30121a09bbe31ed084e7196a99a9197f22eea5c37633e94666c8a4be74c5` |
| SHA-256 do ZIP | `42520e0847e587bce6f621ac757ec54596ce6621d3a047d92170f75f731699e6` | `c285cb69e71f51273fe5ee94a60bd973c1f7f20d98f9badfb4257980c118187d` |
| SHA-256 do certificado | `40c80a8f525871bf75a15e547360a1f05e69ab232bf12fae8053933227da7979` | `a035a39bfefe3dded0cb3137e08312f9846bcf3e33f27a6c5d26658ab586b5b7` |

**Assinatura de teste temporária**, CN=Nuvio Plus Mobile ARM64. O fluxo não dispunha da chave compatível da beta.11 nem usou uma chave estável. Uma próxima compilação com outro certificado poderá precisar de outro pacote para preservar os dados desta beta. A versão indicada aqui é a do ZIP acima. Não instale uma tentativa anterior com o mesmo identificador.

- [Commit compilado 35096ac64756263b21c16c4ef226f24cee502905](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/35096ac64756263b21c16c4ef226f24cee502905). O [HEAD da entrega](https://github.com/maurotrindade77/Nuvio-PlusMobile/commits/android-dns-network-recovery/docs/beta12-arm64.md) é o commit que adiciona este relatório e as imagens. Depois do APK, `7a7c94b9` alterou apenas testes instrumentados e o script de apoio. `2632d744`, `d70fc3f0`, `f11ed748`, `7bc16e02` e `ac3abfd8` acrescentaram ou ajustaram verificações no Actions. Não houve alteração do código distribuído.
- [Job de compilação e validação](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49661287291/job/152960283067) de 15/12/2026 22:16:55 a 16/12/2026 00:35:07 UTC, **2 h 18 min 12 s**. [Job de apoio](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49661287291/job/152960283510) de 22:16:55 a 22:33:03 UTC, **16 min 08 s**. Retenção de 30 dias para APK e medições. As medições ARM64 expiram em 15/01/2027 00:34:52 UTC, as de apoio em 14/01/2027 22:32:55 UTC e as capturas em 15/03/2027 22:16:52 UTC.
- `:androidApp:assembleFullBenchmark`, R8, Baseline Profile, SDK mínimo 24, compilação SDK 37. Sem depuração, atualizador interno desativado e sem `REQUEST_INSTALL_PACKAGES`. AAPT verificou rótulo, versão, pacote e autoridade do FileProvider. O launcher abriu. O teste de detalhes usou intents com o pacote explícito. Links compartilhados entre versões podem exigir seleção pelo usuário. Sem verificação exaustiva de todos os atalhos.
- `apksigner`, certificado, `zipalign -c -P 16 4`, CRC do APK e do ZIP aprovados. Inventário de ELF64 AArch64, duplicatas, assets, conteúdo aninhado e segmentos de carga inspecionados. Comparei as 23 bibliotecas por nome e SHA-256 com o APK original da beta.11, **23 idênticas**. A única ABI é `arm64-v8a`. O alinhamento de 16 KiB é uma verificação estática.
- O Android abriu a beta.11 original e a beta.12 em UIDs diferentes, 10221 e 10222 no emulador. Reabriu a beta.11 com marcador privado sintético e preferência Cloudflare preservados. A candidata não herdou o marcador. O mesmo isolamento foi verificado nas versões 163 e 165 a 168. Não foi tentada uma instalação sobre a beta.11 com certificado diferente. O ensaio não demonstra migração da biblioteca nem preservação de toda preferência individual.
- O Actions baixou o ZIP publicado de novo. Repeti o download autenticado neste ambiente, validei o digest do GitHub e o CRC, extraí a única entrada `nuvio-mobile-full-optimized-arm64-teste.apk` e comparei seu SHA-256 com o do arquivo instalado pelo Android. Nenhum APK de outra arquitetura no ZIP.

## Capturas do APK assinado e caminhos na interface

São capturas do emulador Android, sem edição. A barra tem cinco destinos, com Perfil à direita. A tela foi exercitada em 320, 360, 412 dp, paisagem e tablet. A captura com escala de fonte 1,3 registra a configuração do emulador, sem certificar todas as combinações de tamanho e densidade. As imagens também estão separadas da distribuição no [artefato de interface](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49661287291/artifacts/16948146632).

### Tv Ao Vivo → Canais, Favoritos e Recentes

O convidado começou sem canais. Dois manifestos de teste com o mesmo identificador e endereços diferentes forneceram os mesmos seis IDs de canal. Studio A e Studio B foram exibidos separadamente. A lista apareceu em 4,28 s no roteiro UIAutomator, com três consultas de catálogo. Isso inclui o custo da automação. A estrela não consultou streams. Após selecionar Channel A do Studio A houve uma resolução de stream e uma visita em Recentes, confirmada após reinício. O servidor ofereceu uma playlist HLS finita para exercitar o caminho de TV sem depender de `isLive`. As lives com janela móvel foram ensaiadas separadamente.

| Canais sem add-ons | Favoritos vazios | Recentes vazios | Escala 1,3 |
|---|---|---|---|
| ![Canais](beta12/tv-channels.png) | ![Favoritos](beta12/tv-favorites.png) | ![Recentes](beta12/tv-recent.png) | ![Texto ampliado](beta12/tv-large.png) |

| Todos | Segunda origem | Favorito | Após reprodução |
|---|---|---|---|
| ![Lista conjunta](beta12/tv-joined.png) | ![Origens](beta12/tv-origins.png) | ![Favorito marcado](beta12/tv-starred.png) | ![Recente confirmado](beta12/tv-confirmed.png) |

[320 dp](beta12/tv-320.png) · [360 dp](beta12/tv-360.png) · [412 dp](beta12/tv-412.png) · [Paisagem](beta12/tv-landscape.png) · [Tablet](beta12/tv-tablet.png) · [Seleção](beta12/tv-selection.png) · [Player](beta12/tv-playing.png)

### Detalhes da série → Temporada 1 → cartões de episódios

A automação abriu as séries por link no pacote assinado, com a preferência de notas original do convidado. A captura inicial precedeu a presença dos valores visíveis. Ao chegar aos cartões, o ensaio identificou dois valores em Halo e o primeiro em Os Anéis do Poder. A comparação usa os dados do provedor coletados pelo runner em cada abertura.

| Halo T1 E1 | Halo T1 E2 | Os Anéis do Poder T1 E1 |
|---|---|---|
| ![Contato, 59 minutos, IMDb 7,7](beta12/series-52814-1.png) | ![Liberto, 54 minutos, IMDb 7,1](beta12/series-52814-full.png) | ![Uma sombra do passado, 66 minutos, IMDb 7,3](beta12/series-84773-1.png) |

### Perfil → Configurações → Rede → Consumo de internet

[Perfil](beta12/profile.png) · [Rede](beta12/network.png) · [Histórico vazio](beta12/history.png) · [Item expandido](beta12/expanded.png)

| Escopo | Semana | 12 meses | Este ano |
|---|---|---|---|
| Aplicativo neste celular | ![Semana do app](beta12/uid-week.png) | ![12 meses do app](beta12/uid-rolling.png) | ![Ano do app](beta12/uid-year.png) |
| Reproduções deste perfil | ![Semana do perfil](beta12/active-week.png) | ![12 meses do perfil](beta12/active-rolling.png) | ![Ano do perfil](beta12/active-year.png) |

As imagens do UID foram feitas antes da sessão do canal e as do perfil depois. Mostram momentos diferentes. O gráfico mensal rola horizontalmente. O painel identifica as datas exatas e distingue períodos sem medição.

| Última sessão | Segundo perfil | Recentes limpos | Favorito mantido |
|---|---|---|---|
| ![Sessão expandida](beta12/expanded.png) | ![Perfil separado](beta12/second-history.png) | ![Recentes limpos](beta12/tv-cleared.png) | ![Favorito preservado](beta12/tv-preserved.png) |

O roteiro trocou o perfil local de teste com o aplicativo parado. No segundo perfil, [Favoritos](beta12/second-Favorites.png), [Recentes](beta12/second-Recent.png) e histórico estavam vazios. Ao voltar ao primeiro, limpar Recentes manteve o favorito e [a reprodução no medidor](beta12/preserved-history.png). Isso não exercita a troca de conta no meio de uma resposta.

### TV em português do Brasil

No [teste em pt-BR](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49686152134/job/153047859915), o catálogo do Studio B retornou um HTTP 503. O Studio A continuou disponível em Todos. A estrela incluiu e removeu um favorito sem chamada de stream. Recentes permaneceu vazio. Após a recuperação, selecionei Studio B e Esportes. O servidor recebeu duas solicitações de Esportes para o Studio B, incluindo uma página adicional vazia, e nenhuma dessa categoria para o Studio A. Foram oito chamadas de catálogo ao todo. Reduzir a largura para 320 dp preservou o filtro. A margem do rótulo central ficou estreita, com risco de corte na borda em 320 dp. O [artefato original](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49686152134/artifacts/16948726925) expira em 15/01/2027 00:48:30 UTC. O job durou 4 min 32 s.

| Canais com B fora do ar | Favoritos | Recentes | Esportes em 320 dp |
|---|---|---|---|
| ![Studio A disponível](beta12/pt-channels.png) | ![Estrela selecionada](beta12/pt-star.png) | ![Sem visita](beta12/pt-recent.png) | ![Studio B selecionado](beta12/pt-narrow.png) |

[Seletor de add-ons](beta12/pt-sources.png) · [Esportes](beta12/pt-sports.png) · [Fim da paginação](beta12/pt-end.png)

## Como foram feitos os testes

Trabalhei na [branch android-dns-network-recovery](https://github.com/maurotrindade77/Nuvio-PlusMobile/tree/android-dns-network-recovery), partindo de [7f6ee271](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/7f6ee27176b447131005ea56a10ea8183a5e461e). O código compilado da beta.11 era [e587f98c](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/e587f98c3be77299605785fee2694bd6bb64d855). Recuperei o [ZIP original da beta.11](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49322553373/artifacts/16790025365) e verifiquei tamanho, SHA-256, pacote e certificado.

- **Host** — testes JVM e Robolectric do Android Full. Modelos de consumo em bytes, calendários e respostas simuladas exercitam regras. Eles não medem uma rede móvel.
- **Android de apoio** — FullDebug x86_64, API 36, páginas de 4 KiB. Testes instrumentados em processos separados com mídias do repositório. Nenhum APK dessa arquitetura para distribuição.
- **APK distribuído** — Android 16, API 36, x86_64 com tradução ARM64 por `libndk_translation.so`, páginas de 4 KiB. Rede virtual do emulador, servidores controlados, origens HTTP e HTTPS, redirecionamentos, TLS de teste restrito ao emulador e torrent privado sintético. Perfil convidado de teste, sem credenciais do Mauro. O componente de ensaio começa desativado e sem exportação, habilitado explicitamente no emulador.
- **Fora do laboratório** — sem ARM64 nativo, aparelho com páginas de 16 KiB, Moto G34 5G, contas privadas ou rede da operadora. Os nomes e os títulos visíveis nas capturas são públicos ou de teste.

## Histórico das tentativas

| Execução | Resultado e providência |
|---|---|
| [700e4b52](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49615442886) | A compilação falhou no interceptor de rede. Corrigi o retorno ao envolver a leitura do corpo da resposta. |
| [b5e24957](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49617141265) | 2.882 testes de host, 61/61 no apoio, 40/40 aberturas assinadas. ZIP íntegro. A leitura de áudio faltou a 42 ms do fim. As [capturas iniciais](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49617141265/artifacts/16928502593) mostraram contraste ruim na TV e o gesto de teste não revelou o segundo cartão de Halo. O HLS em loopback serviu 3.697.847 bytes. O canal entrou em Recentes e no histórico com oito segundos e “Sem medição”, coerente com a exclusão do loopback. Corrigi o contraste, o gesto, a identificação dos dados de IMDb e passei o ensaio de consumo para a interface de rede virtual. |
| [Medições anteriores](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49617141265/artifacts/16927643246) | Na primeira série, `startup.jsonl` continha o rótulo da beta.10 para a beta.11. Conferi pacote, ordem, modo, tempo e CPU das 80 linhas contra `startup-samples.txt`. O script agora exige essa conferência ao reler aquele arquivo e usa a revisão correta nas novas coletas. Os originais foram preservados. |
| [9b3c45fa](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49654762420) | 2.884 testes de host, instalação e configurações HTTP aprovadas. O ADB ficou offline ao reiniciar o daemon depois das capturas. A execução terminou sem APK publicado. As [imagens](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49654762420/artifacts/16936436932) ainda mostravam reticências em 320 dp. Ajustei a largura da barra, o tamanho do texto, a prévia de navegação e a espera pelo ADB. |
| [Apoio no mesmo commit](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49659655131) | Na primeira execução 60/61, falha em ASS sem pausa na rodada 1. Na repetição 60/61, falha com legenda desmarcada sem pausa na rodada 4. Ambos registraram `ComposeRuntimeError` na inicialização, antes da criação do MPV. |
| [35096ac6](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49661287291) | No apoio x86_64, 60/61. A falha de montagem voltou com a legenda desmarcada na rodada 7. A execução do pacote ARM64 é independente. |
| [7a7c94b9](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49664379459) | Isolei a entrada do player após a composição inicial da Activity de teste e a saída antes de restaurar preferências. Nenhuma mudança no APK. [61/61](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49664379459/artifacts/16940170666) em 16 min 19 s, carga MPV mediana de 312 ms e máxima de 556 ms, três testes locais e o de documentos aprovados. |
| [Confirmação](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49667579743) | [Mais 61/61](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49667579743/artifacts/16941092915), mediana 210 ms e máxima 572 ms. Nas duas repetições após a mudança, zero bloqueios registrados e zero consultas de contingência. A primeira legenda dos três casos originais da primeira repetição apareceu em 2.000 ms. Passaram também os três testes de reprodução e a rotação, retomada, revogação e recusa de reabertura do documento. Dois resultados positivos não eliminam o risco de intermitência. |

## Implementação e limites de cobertura

| Frente | Implementação e evidência | Limite |
|---|---|---|
| Navegação | No Android, Início → Busca → Tv Ao Vivo → Biblioteca → Perfil. A nova aba usa chave própria, mantendo os destinos antigos. Barra clássica e flutuante, prévia e indicador adaptados ao número de itens. Testes em `RootTabHostTest` e capturas do aplicativo. | TV conferida em inglês e pt-BR. Medidor em pt-BR. TalkBack, todos os temas e estilos, o gesto de retorno em cada orientação e a interface completa em português ainda precisam de revisão no telefone. |
| Canais | `TvScreen.kt` filtra instalações ativas e catálogos de tipo `tv`, com no máximo três cargas simultâneas, categoria quando declarada, paginação condicional, busca local e nova tentativa por origem. Dados de catálogo entram em memória ao abrir a seção. As iniciais identificam itens sem arte. | O cartão usa iniciais mesmo se há logo. Não há guia de programação. Catálogo que exige uma consulta de busca fica fora do seletor. Sem prova de contratos que exigem ID de vídeo distinto, de provedores só de streams ou de categorias dos add-ons privados. |
| Origem e sessão | A instalação e o manifesto produzem uma chave opaca. Um canal é identificado pela origem, tipo e ID. A seleção abre o fluxo de fontes dessa instalação. Resultados de busca com origem de TV identificada usam o mesmo caminho. O registro de progresso de VOD exclui a TV. | Trocar a URL de instalação pode deixar o favorito indisponível. Revalidar em BestCine e Fênixtv. Somente origens identificáveis são creditadas. O teste não abrange todas as formas de busca, expiração de credenciais ou troca durante resposta pendente. |
| Favoritos e Recentes | A estrela é independente e idempotente. Em `MobileUsage.kt`, avanço de posição e imagem, com avanço do áudio quando o motor expõe o contador, confirma uma visita. Sem confirmação na mera seleção. `UsageLedger.kt` deduplica antes do limite. O host intercalou duas origens, assistiu A–L e reviu E. Resultado **E, L, K, J, I, H, G, F, D, C**. | Favoritos não têm limite de dez. Rotas sem contadores suficientes, streams somente de áudio, rotação e recuperações em sequências longas exigem teste físico. Além do modelo, a seção de verificações adicionais registra 25 sessões de canais no APK assinado. |
| IMDb | `GenerateRuntimeConfigsTask` rastreia as origens HTTPS. Propriedade local não vazia precede o ambiente e o padrão público. Verificações limpa, incremental e propriedade vazia com ambiente passaram. Ambas as configurações presentes no FullBenchmark. Consulta por ID IMDb antes da conversão TMDB. Cache e requisições em curso por perfil e provedor. | Respostas vazias ou falhas transitórias têm nova oportunidade após 20 s. Resposta não vazia fica até 5 min no cache do provedor, com recomposição das lacunas pela outra fonte. A aplicação distingue falhas em log, mas não conserva todas as categorias no cache. Sem matriz completa de falhas de rede, credencial e troca de perfil. |
| Correspondência | A nota do episódio conserva série, provedor, ID, temporada, episódio e data até o selo. Prioridade para ID inequívoco, depois temporada/episódio com numeração IMDb quando disponível e data única como apoio. Valor válido na escala até dez e rejeição de zero, inválidos e ausência de votos explicitada. | Testes de host cobrem duplicatas, especiais, data ambígua, numeração alternativa, visibilidade e carrossel/lista. Não foram ensaiadas todas as combinações de animes, tamanhos de texto e preferências no APK. |
| Dados de consumo | Aplicativo e reproduções são visões independentes. `AtomicFile` no armazenamento privado sem backup, gravação serial fora do player, intervalos de cinco segundos com atividade e coletas nas transições. Dias civis, somas em 64 bits, MB/GB decimais, período interativo, tempo monotônico e últimos dez independentes do período. | Uma interrupção abrupta pode perder incrementos ainda não gravados por título. Persistência diária sem recorte automático dos 13 meses. Viradas sem detalhe suficiente são marcadas com lacuna e lançadas no dia da leitura. Não há interpolação. |
| Limpezas | Controles separados com confirmação para Recentes, últimas reproduções, consumo do perfil e medição geral. Limpar os dez itens mantém acumulados. O agregado geral não armazena títulos. Os títulos abaixo do gráfico vêm exclusivamente do perfil ativo. | Não foi demonstrada a exclusão sob todas as corridas com lotes atrasados, nem o ciclo completo de troca de conta com transferências simultâneas. |

### Notas e origem dos dados

A beta.11 podia encerrar a consulta antes de qualquer requisição por falta das bases. Também bastava uma nota válida na primeira resposta para impedir o complemento. Na beta.12, a primeira resposta útil é exibida e a secundária preenche só as lacunas identificadas. No teste controlado, a primária trouxe 7,7 no E1. A secundária trouxe 6,0 no E1 e 7,1 no E2. Resultado 7,7 e 7,1, uma consulta por fornecedor, sem consulta adicional na repetição. A primária completa dispensou a secundária. O E2 de outra temporada não preencheu o cartão. O teste de visibilidade da nota geral é separado. Não se comprovou um cabeçalho real de Halo com 7,3 neste convidado.

O serviço [Tapframe](https://imdb.tapframe.space/api/shows/tt2934286/season-ratings) respondeu HTTP 503 na verificação local. O [SeriesGraph para Halo](https://seriesgraph.com/api/shows/52814/season-ratings) respondeu HTTP 200. A rota [dos Anéis do Poder](https://seriesgraph.com/api/shows/84773/season-ratings) também forneceu dados identificados. O cliente de produção exige o campo explícito `imdb_rating`. A nota de comunidade e o campo genérico `vote_average` isolado não autorizam o selo. Os metadados dos cartões no emulador vieram de add-on controlado, sem nota de episódio. A aplicação consultou as fontes externas. A conferência independente do SeriesGraph forneceu os valores abaixo, sujeitos a atualização. O resultado visual sozinho não identifica qual servidor respondeu ao aplicativo.

| Série e ID | Episódio e data | ID IMDb do episódio | Duração | IMDb e votos observados | Comunidade |
|---|---|---|---|---|---|
| Halo · tt2934286 · 52814 | T1 E1 · 24/03/2022 | tt8631904 | 59 min | 7,7 · 10.009 | 7,0 |
| Halo · tt2934286 · 52814 | T1 E2 · 31/03/2022 | tt8631908 | 54 min | 7,1 · 7.146 | 6,5 |
| Os Anéis do Poder · tt7631058 · 84773 | T1 E1 · 01/09/2022 | tt9788618 | 66 min | 7,3 · 68.164 | 7,5 |

### Entenda o consumo

**Não some os dois painéis.** O total por UID inclui atividades como capas, catálogos e tentativas com erro. Pode incluir tráfego doméstico, local e VPN. O painel do perfil mede conteúdo observado em outra camada. Nenhum resultado equivale à franquia da operadora.

| Rota | Fonte e cobertura | O que falta |
|---|---|---|
| Instalação | Deltas de `TrafficStats` do próprio UID, reinício pelo BOOT_COUNT, UID, relógios, RX e TX. Reinício, regressão ou indisponibilidade geram nova referência com lacuna. Mudança de rede ou VPN envia intervalos incertos para rede indeterminada. | Sem reconciliação automática via NetworkStatsManager. Uma rede que muda entre coletas pode ficar imprecisa. Validar VPN, processos auxiliares, rede doméstica e dados móveis no aparelho. |
| Media3 e OkHttp | Interceptor de rede lê o corpo recebido antes do cache. Abrange requisições pelo cliente medido, inclusive manifestos, segmentos, áudio, chaves, legendas e recargas. Leituras de arquivo e cache não repetem a transferência. | Envio HTTP e overhead de rede indisponíveis por título. Nem toda legenda baixada fora da sessão ou pré-carga anterior ao player tem vínculo. Comparação byte a byte por rota incompleta. |
| libmpv | Na ponte MPV, contagem do corpo remoto pelo cliente de sessão antes da reescrita. Exclui servidor de loopback e cópias locais. | Rotas nativas que não usam a ponte têm cobertura parcial. Um arquivo local pode receber tráfego de legenda externa. |
| Torrent | Diferenças dos contadores cumulativos de payload recebido e enviado por geração quando há um torrent e um stream ativos. Exclusão de verificação, entrega e cópia local. Exclusividade incerta marca cobertura parcial. | A biblioteca fornece agregados. Não se atribui tráfego concorrente indiscriminadamente. Sem prova de toda a pré-carga, torrents reutilizados, vários torrents, envio posterior ou correspondência byte a byte com pares reais. |
| RTSP, Usenet, player externo | Reprodução RTSP testada separadamente. O UID mede somente a parcela do app. | Sem contagem confiável de mídia por item nesses caminhos. O tráfego de outro aplicativo está fora do UID. |
| Sessões e eventos | A mesma confirmação alimenta TV e histórico de consumo. Chaves e objetos de sessão preservam o destino dos incrementos tardios. As leituras cumulativas usam o maior valor aceito por geração. | Sem diário persistente de cada lote HTTP e tentativa. Faltam estresse de simultaneidade e teste integrado completo com duas recuperações, troca de perfil durante respostas e um episódio real. |

**21 verificações de cálculo** agrupadas em cinco testes de host em `Beta12Test.kt`. P2P simulado de 1.080 MB + 120 MB resultou em 1,20 GB sem repetir o lote. A tentativa falha de 42 MB ficou separada. Na troca de rede, 120 + 40 indeterminados + 80 deram 240 MB. Com recargas e lote tardio o canal chegou a 292 MB e o episódio ficou em 15 MB. Onze títulos deixaram dez linhas e 11 GB. Rever o segundo por 250 MB elevou o total a 11,25 GB. O delta de 11 bilhões de bytes e 48 enviados, reinício, indisponibilidade, queda e zero válido foram exercitados. Em 15/12/2026, semana, 12 meses e ano retornaram 900, 1.500 e 1.400 MB, incluindo testes separados de virada do ano, segunda-feira e ano bissexto. Esses dados são simulados.

## Desempenho e regressões

Os arquivos `host-names.txt` mostram **2.884 testes Android Host Full aprovados**, 13 novos em relação aos 2.871 do controle, zero removidos, falhos, com erro ou ignorados. Nove testes em `Beta12Test` cobrem sessão, volume, rede, calendário, relógio, listas, catálogos e dados de notas. Quatro novos em `EpisodeRatingFallbackTest` cobrem configuração, resposta parcial, numeração alternativa e ambiguidade. A suíte também exercita os destinos antigos, DNS do sistema e Cloudflare, A/AAAA, tempo de vida, Age, cancelamento, mudanças de rede simuladas, erro 1002 e as preferências de reprodução. Não foi reproduzido um 1002 natural no aparelho.

### Aberturas HLS pareadas

Valores em **mediana / p95 / máximo**. Vinte aberturas em cada célula, sem falha nas 80. Ordem beta.11 → beta.12 → beta.12 → beta.11, alternando ciclos frios e quentes. O modo frio encerrou o processo antes da abertura. Não equivale a limpar o cache de disco. Mesma origem HLS de teste para os dois APKs. O ponto HLS mede o tempo até a verificação de 2,6 s de posição. CPU por variação de ticks do processo e memória por dumpsys.

| Versão | Condição | Ponto HLS (ms) | 1º quadro (ms) | 1º áudio (ms) | CPU (%) | PSS (KiB) | Java (KiB) | Nativa (KiB) |
|---|---|---|---|---|---|---|---|---|
| beta.11 | Frio | 3530,5 / 3827 / 3839 | 381,5 / 574 / 590 | 594 / 796 / 843 | 23,8 / 24,59 / 25,99 | 116683,5 / 118873 / 126752 | 31084 / 32136 / 34348 | 23112 / 23612 / 23724 |
| beta.12 | Frio | 3534,5 / 3820 / 3878 | 396,5 / 581 / 617 | 605 / 786 / 836 | 23,62 / 25,52 / 25,55 | 118174,5 / 119253 / 119894 | 31830 / 32404 / 32584 | 23292 / 23784 / 23980 |
| beta.11 | Quente | 3283,5 / 3533 / 3543 | 220 / 239 / 243 | 444 / 484 / 489 | 18,23 / 20,37 / 21,62 | 110388,5 / 126371 / 126536 | 19034 / 22132 / 22144 | 22806 / 23304 / 23500 |
| beta.12 | Quente | 3281,5 / 3541 / 3568 | 220 / 247 / 303 | 428 / 473 / 491 | 17,68 / 19,48 / 20,05 | 109898,5 / 132110 / 134255 | 19482 / 23644 / 24336 | 23068 / 23412 / 23600 |

A frio, a mediana da beta.12 subiu 4 ms no ponto HLS, 15 ms no primeiro quadro, 11 ms no primeiro áudio e 1.491 KiB em PSS. Aquecida, o ponto caiu 2 ms e o áudio 16 ms, com a mesma mediana de primeiro quadro. O p95 de PSS aquecido aumentou 5.739 KiB. A série anterior também mostrou maior mediana fria de PSS (+1.512,5 KiB) e áudio (+17,5 ms), em outra máquina do Actions. Os dados sugerem custo adicional a frio, sem isolar sua causa. Não foram medidos em separado o medidor desligado, gravações, pausas de GC, catálogo em paralelo e detalhes com cache frio/quente. Não há prova de equivalência de desempenho no aparelho.

### Troca de motor, HEVC e fim da mídia

O Media3 isolado falhou com 4003 em Main 10 H150 nas duas versões, no arquivo local em 247.000 ms e em Range no início. As linhas abaixo exigem falha inicial, tentativa de libmpv ligada à mesma sessão e avanço observado. A coluna de tempos contém os marcos registrados pelos diagnósticos e pelo ensaio, em milissegundos. As imagens distintas são hashes do centro da imagem com variação de luminância. Não medem a taxa de quadros.

| Caso | Resultado | Alvo → retomada → último ponto (ms) | Erro → troca → A/V (ms) | Leituras ausentes | Paradas | Descartes finais | Imagens distintas / amostras |
|---|---|---|---|---|---|---|---|
| screenLocal | PASS | 247000 → 247106 → 550488 | 238 → 1468 → 7635 | 0 | 0 | 2600 | 10 / 10 |
| screenRemote | PASS | 247000 → 247022 → 550655 | 1424 → 3760 → 12172 | 0 | 0 | 2662 | 10 / 10 |
| screenRedirect | PASS | 247000 → 247022 → 547822 | 1785 → 4968 → 15464 | 0 | 0 | 2657 | 9 / 10 |
| screenTorrent | PASS | 247000 → 247022 → 550196 | 372 → 4191 → 13905 | 0 | 0 | 2690 | 10 / 10 |
| tierRemote | PASS | 247000 → 247938 → 254769 | 834 → 2867 → 14340 | 0 | 0 | 111 | 1 / 1 |
| tierSaved | PASS | 254769 → 254769 → 319253 | 1400 → 3717 → 11854 | 0 | 0 | 608 | 2 / 2 |
| tierTorrent | PASS | 247000 → 247022 → 549780 | 325 → 6096 → 15256 | 0 | 0 | 2851 | 10 / 10 |
| tierRedirect | PASS | 247000 → 247022 → 547531 | 1809 → 5057 → 15489 | 0 | 0 | 2753 | 9 / 10 |
| tierEac3 | PASS | 247000 → 247106 → 311715 | 1697 → 4763 → 14075 | 0 | 0 | 628 | 2 / 2 |
| tierLocal | FAIL | 0 → 0 → 1434141 | 246 → 1575 → 6651 | 1 | 0 | 12833 | 34 / 47 |

- Os quatro casos `screen` usam H150 e os seis `tier` usam L150. Local é arquivo, Remote é HTTP 206, Redirect é redirecionamento HTTPS, Torrent é torrent privado multifarquivo, Saved reabre progresso salvo e Eac3 troca a faixa de áudio do ensaio. O arquivo de índice 1 foi selecionado e o envio P2P ficou desligado. Os cinco casos históricos de perda de posição passaram, inclusive a retomada de 254.769 ms. O torrent real de Dragon Ball ficou pendente.
- O teste de 23:54,183 usou MKV HEVC Main 10 `hvc1.2.4.L150.90`, 1920 × 1080 a 24 fps, AAC e SRT. SHA-256 `c08108122f4ccd9f1ae59100224d0d00437423fea3be8cb4c5ce75f41058e1cf`. As mídias são geradas no job. O arquivo desta execução difere em hash do gerado na execução histórica. A troca ocorreu na abertura. A posição atravessou 04:07 de 246.314 para 249.980 ms, com áudio em 246.408 e 249.970 ms. Houve 402 amostras MPV, intervalo máximo 3.695 ms e zero paradas de posição.
- **Falha em tierLocal.** A revisão automática do ARM64 retornou `INCOMPLETE / FAILED ['tierLocal', 'functional failure']`. Reproduzi o resultado localmente com as medições baixadas. O teste de regressão do próprio revisor passou. A compilação permite publicar uma edição experimental nesse estado. O registro adicional observou áudio 1.433.529 ms com posição 1.433.516 ms. Na posição 1.433.850 ms, a 333 ms do fim, `audio-pts` já era nulo com reprodução ativa. A posição chegou a 1.434.141 ms com quadro estimado 34.419 e `ended=true`, a 42 ms da duração. O motor informou fim de arquivo. O teste registra −1 na ausência do relógio e reprova a leitura. É compatível com esvaziamento da saída de áudio no fim. Não se demonstrou corte audível nem continuidade audível até o último instante. Não substituí o valor ausente pela posição do vídeo.
- Houve **12.833 descartes** na decodificação por software da mídia completa, contra 298 na execução inicial da beta.12 em outro runner. Apesar do avanço do relógio, não é possível afirmar fluidez. O arquivo e Range de HEVC Main 8 passaram com zero descarte, AVC com 6 e 1, AVC/E-AC-3 com 9 e 1. Os controles isolados têm cerca de 9:15. O controle AVC longo executou troca injetada após 247.064 ms e mais 60.612 ms de avanço após o retorno. Faltou reprodução integral de um AVC de 23:20.
- **40/40 aberturas no assinado**. Dez por condição sem legenda, desmarcada, SRT e ASS. As quatro longas passaram de 60 s. SRT no primeiro ensaio longo apareceu a 1.750 ms com diferença de 28 ms do áudio. O contador de primeira legenda ASS retornou −1, sem comprovação visual de cada estilo. Em ensaio de legenda separado, primeira indicação aos 2.083 ms com pausa e 2.041 ms sem pausa, ambas removidas. A seção de tentativas registra as falhas intermitentes de inicialização do Compose no teste instrumentado.
- As seis sequências de ida e volta passaram em HLS, DASH, live, progressivo e duas falhas injetadas. O segundo incidente ocorreu após 21.167 ms de progresso saudável. Há prova da troca manual e da automática. O teste de interface conferiu opções de tentar novamente e trocar fonte. Não se confirmou toda combinação de velocidade, faixa, pausa, prioridade, live TS e opção Voltar com provedores reais.
- **HTTP e live.** Sempre permitir na instalação nova. Bloquear, Perguntar e Sempre permitir sobreviveram ao reinício. Confirmação, cancelamento, revogação, consentimento, troca de formato, MIME genérico, HLS com chave, legendas, Range, redirecionamentos, isolamento de origem, filtros, histórico e RTSP autenticado passaram nos cenários controlados. O teste de live registrou 5.763 ms de rebuffer. Um 404 transitório foi tolerado e o 410 permanente ficou limitado a uma recarga. Duas interrupções HLS renderizaram mais 60.315 e 60.279 ms de áudio e vídeo, com prontidão em 222 e 183 ms após a intervenção. DASH dinâmico avançou 60.209 ms após retomada, pronto em 205 ms. Esses tempos não medem toda a indisponibilidade da fonte. Faltaram séries completas dos tempos de interrupção por cenário, renovação com add-on real e validação visual de todos os controles do player, busca, biblioteca e Continuar assistindo.

## Verificações adicionais no APK publicado

Estas verificações usam o arquivo de distribuição baixado do Actions. Antes da automação, o runner compara o SHA-256 do arquivo instalado com o da distribuição. O trecho inicial de cada log relê a análise da compilação, inclusive os erros 4003 e a reprovação de `tierLocal`. A etapa seguinte abre um emulador novo. Resultados dessas duas etapas não representam repetições do mesmo teste. O aviso de ausência de URL para o submódulo `libass-android` veio da limpeza de `actions/checkout` depois do envio dos artefatos.

### Consumo por canal

O [roteiro de teste](../.github/scripts/beta12-scenarios.py) usou o mesmo conteúdo HLS de 40 s nas duas condições. Cada execução começou em emulador próprio. O servidor conta comprimentos de corpos antes de escrever no socket. O cliente conta leituras de corpos de mídia. Esses dois pontos podem divergir no cancelamento. O servidor excluiu catálogos e resolução da fonte dessa soma. As comparações usam os bytes gravados pelo aplicativo após reiniciar.

| Cenário | Corpos no servidor | Recebido por título | Diferença | Tempo assistido registrado |
|---|---:|---:|---:|---:|
| Encerramento forçado durante a reprodução | 3.697.847 B | 3.550.085 B | −147.762 B (−4,00%) | 9,548 s |
| Voltar, Início e espera de 7 s antes de reiniciar | 3.697.847 B | 3.697.847 B | 0 B | 18,687 s |

A asserção de igualdade **falhou** no primeiro caso. A espera do segundo caso permitiu concluir o ciclo de leitura e persistência. A diferença pode incluir tanto dados em trânsito quanto incrementos em memória ainda sem gravação. Não dá para separar essas parcelas pelo log. Nos dois ensaios houve uma visita em Recentes e um item de consumo. A interface mostra **Parcial** porque o envio HTTP por item é desconhecido. A igualdade no recebimento na saída normal não valida o tráfego de rede total, outros motores ou a recuperação de todos os bytes após uma interrupção abrupta.

| [Encerramento forçado](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49661287291/job/152960283067) | [Saída pelo Android](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49685020981/artifacts/16948715975) |
|---|---|
| ![Item com 3,55 MB recebidos](beta12/expanded.png) | ![Item com 3,70 MB recebidos](beta12/expanded-normal.png) |

Na [primeira repetição](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49685020981/job/153043997480) de 6 min 15 s, a verificação do canal passou. A etapa seguinte do mesmo job falhou. O Android recusou abrir a Activity privada de teste em ambas as versões com o usuário comum do shell. Não houve amostra HEVC dessa tentativa. Corrigi a preparação do ADB no emulador de CI em `7bc16e02`, mantendo o componente privado e desativado na instalação normal. O artefato dessa tentativa expira em 15/01/2027 00:42:57 UTC.

### Conferência dos episódios

A [captura integral do segundo episódio de Halo](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49685183646/artifacts/16949240246) veio de [nova abertura da série](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49685183646/job/153044550167), com os mesmos valores nos dois episódios. Duração do job de 3 min 23 s, expiração em 15/01/2027 00:41:08 UTC. O add-on de teste forneceu dois episódios de cada série. As conferências externas localizaram a nota IMDb de ambos por série. Em Os Anéis do Poder os dois números coincidiram, então o texto sozinho não distingue os episódios. A tabela acima usa o primeiro cartão com nome, ID, duração e data conferidos. O log de interface não enumera todas as linhas recebidas internamente de cada provedor.

### Últimos dez no APK distribuído

Na [execução de 25 sessões HLS](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49686405532/job/153048723211), cada seleção abriu o canal no player do APK assinado. Os catálogos de teste intercalaram Studio A e Studio B, com os mesmos seis IDs internos nas duas origens e letras distintas para identificação visual. O roteiro pressionou Início após 7 s, esperou mais 6 s e leu o registro persistido, antes de encerrar o processo para a próxima seleção. O [arquivo de medições](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49686405532/artifacts/16949159109) contém `history-check.txt` e a [captura dos dez canais](beta12/tv-ten.png). Duração de 11 min 30 s, expiração em 15/01/2027 00:57:02 UTC.

| Seleção | TV e histórico do consumo, do mais recente para o mais antigo | Recebido no último item | Acumulado do perfil |
|---|---|---:|---:|
| A até K | K, J, I, H, G, F, E, D, C, B | 3.697.847 B | 35.202.667 B |
| Rever B | B, K, J, I, H, G, F, E, D, C | 2.772.323 B | 37.974.990 B |
| A até L na sequência seguinte | L, K, J, I, H, G, F, E, D, C | 3.329.931 B | 72.719.606 B |
| Rever E | E, L, K, J, I, H, G, F, D, C | 2.772.323 B | 75.491.929 B |

**Listas e soma interna aprovadas. Comparação externa reprovada.** As 25 verificações de origem, ordem, deduplicação e soma das sessões registradas passaram. Conferi de novo as 25 linhas a partir do arquivo baixado. Na última asserção, o servidor somou 92.446.175 B e o perfil, 75.491.929 B. Diferença de 16.954.246 B a menos (18,34%). Seis sessões coincidiram, 19 ficaram abaixo e nenhuma acima. Os acumulados mantiveram os bytes já gravados dos itens removidos. Não houve sinal de dupla contagem nesta série.

O experimento combina reprodução curta, execução em segundo plano e parada forçada entre seleções. O player pode ter requisições ainda em andamento na leitura do arquivo. Em 18 das 19 divergências a diferença é múltipla de 188 B, o tamanho de pacote MPEG-TS usado na mídia. Isso é compatível com segmentos inteiros fora da última gravação. O teste não distingue com precisão requisições canceladas, dados ainda no socket e lotes ainda sem gravação. O percentual descreve esta série e não deve ser usado para corrigir outros valores. **Use a medição por título como parcial**, sobretudo ao sair rapidamente ou encerrar o processo.

### Repetição pareada do HEVC Main 10

A [execução corrigida](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49686232500/job/153048140053) durou 16 min 08 s. O [artefato com amostras de áudio, vídeo e interface](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49686232500/artifacts/16948724288) expira em 15/01/2027 01:00:35 UTC. Nesta repetição, o teste de saída normal também registrou exatamente 3.697.847 B recebidos por título e 3.697.847 B no servidor, com 16,643 s assistidos.

O mesmo emulador executou `screenLocal` nos dois APKs originais, primeiro beta.11 e depois beta.12. O arquivo Main 10 H150 foi gerado uma vez no job. O Media3 informou 4003 e a aplicação recuperou com libmpv por software em ambos.

| APK | Retomada (ms) | Posição final / áudio (ms) | Erro → troca → A/V (ms) | Paradas / descartes | Imagens distintas |
|---|---:|---|---|---|---|
| beta.11 | 247.022 | 549.613 / 549.578 | 181 → 1.309 → 6.624 | 0 / 0 | 9 de 10 |
| beta.12 | 247.022 | 549.821 / 549.821 | 246 → 1.616 → 7.183 | 0 / 0 | 9 de 10 |

A retomada passou de cinco minutos nos dois casos, sem leituras ausentes. O marco de áudio e vídeo ocorreu 559 ms mais tarde na beta.12 neste par. O descarte elevado da execução principal não se repetiu no mesmo cenário da beta.12 neste novo runner. Um par em ordem fixa não isola uma diferença de versão. Essa medição também não cobre o fim do arquivo L150 de 23:54. A reprovação do relógio final permanece.

## Roteiro físico pendente no Moto G34 5G

1. **Tv Ao Vivo** — com as instalações autorizadas de BestCine e Fênixtv, conferir o que cada manifesto oferece, selecionar Esportes quando disponível, comparar canais homônimos e testar a estrela. Voltar do player, girar a tela, testar TalkBack e verificar Recentes e a ausência do canal em Continuar assistindo.
2. **Player e P2P** — na fonte autorizada do episódio de Dragon Ball, passar naturalmente por 04:07 e depois retomar desse ponto. Observar ao menos cinco minutos e o fim, incluindo fluidez, áudio, legenda e progresso. Registrar o motor usado, sem copiar links ou dados de pares.
3. **Consumo** — em uma sessão curta, passar de Wi-Fi para dados móveis e de volta. Conferir o período e o item expandido nos dois escopos, repetir com cache e, se usada, VPN. Observar rede indeterminada e envio indisponível. Comparar o total da instalação com o Android no mesmo intervalo, sem somar o painel do perfil.
4. **Notas** — com os add-ons habituais e a preferência Mostrar, conferir Halo T1 E1 e E2 e Os Anéis do Poder T1 E1 com as notas IMDb do momento. Verificar a nota geral separadamente, a versão em lista, a opção de ocultar episódios não vistos e a persistência após reabrir.
