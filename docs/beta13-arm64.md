# Nuvio Plus Mobile 1.1.0-beta.13 · ARM64

[Baixar o ZIP da candidata](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49779788441/artifacts/16992198290) · [Compilação](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49779788441) · [Código compilado](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/9e4a79360bdc5bfef10cde6ef6469f0b61707f52) · [Histórico do relatório](https://github.com/maurotrindade77/Nuvio-PlusMobile/commits/android-dns-network-recovery/docs/beta13-arm64.md)

**Candidata experimental. Instalação independente.** Extraia o único APK e instale ao lado da beta.12. Mantenha o aplicativo anterior e seus dados. A beta.13 começa com Favoritos, Recentes e consumo local vazios. Conta, add-ons, DNS e preferências podem exigir configuração. A assinatura temporária da beta.12 original impede garantir atualização sobre ela. A candidata usa outra chave temporária de teste. Uma próxima compilação sem a mesma chave exigirá outro pacote para preservar esta instalação.

| Identificação | Verificação |
|---|---|
| Celular | Nuvio Plus Mobile Teste • Beta 13 |
| Pacote | `com.nuvio.plus.performance.beta13` |
| Variante | FullBenchmark otimizada, 1.1.0-beta.13 (171), Android API 24 ou superior, somente arm64-v8a |
| APK | 68.376.675 B, mais 12.640 B em relação à beta.12 |
| ZIP | 61.712.405 B, mais 12.423 B. Expiração indicada em 15/01/2027 às 08h17min10s de Brasília |
| SHA-256 do APK | `1cb05de3bc19612fe062a3e26f0de2e40a4eee1d9d0a0ed8f474e3ed658923ab` |
| SHA-256 do ZIP | `bd3f94200fe5c7fea55176fcc0a572f433b206a203f02176a68d16c18980044b` |
| SHA-256 do certificado | `a8e9c28a70d6ffc22f2e200103b904c75e94b030f66ff41840f2e8756aa355c6` |

[Estados em JSON](beta13/requisitos.json) · [Execuções e artefatos](beta13/execucoes.json) · [Dados de vídeo](beta13/video.json) · [Marcadores](beta13/marcadores.json) · [Legendas](beta13/legendas.json) · [Torrent](beta13/torrent.json)

### Referências e integridade

Trabalhei em `android-dns-network-recovery`, a partir de [46ce19b8](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/46ce19b8bb7b0bf66000ccb72b924c5b185e82fe). Recuperei o [ZIP original da beta.12](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49661287291/artifacts/16948261119) compilado de [35096ac6](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/35096ac64756263b21c16c4ef226f24cee502905). O controle é `com.nuvio.plus.performance.beta12` (170). Conferi os 61.699.982 B do ZIP, 68.364.035 B do APK e os três SHA-256.

| Controle original | SHA-256 |
|---|---|
| ZIP | `42520e0847e587bce6f621ac757ec54596ce6621d3a047d92170f75f731699e6` |
| APK | `5c228b7f3a09025e3121587a331f2470c6b8dca2e4a155a5bf57243a4addbe54` |
| Certificado | `40c80a8f525871bf75a15e547360a1f05e69ab232bf12fae8053933227da7979` |

O download autenticado da candidata passou na comparação com o digest publicado, no CRC externo e interno e na contagem de entradas. Li o certificado do bloco de assinatura v2 e comparei o conteúdo com o APK de controle. As [23 bibliotecas](beta13/libraries.json) são ELF64 AArch64 e preservam individualmente os 23 hashes. Todos os segmentos carregáveis têm alinhamento mínimo de 16 KiB. As bibliotecas estão comprimidas no ZIP interno, portanto o campo de alinhamento do offset no ZIP descreve a entrada comprimida. A execução ocorreu em páginas de 4 KiB. Dos 322 assets, mudaram os três recursos de idioma da TV e os dois arquivos do Baseline Profile. Conferi os mesmos três conjuntos PEM nas versões, incluindo ISRG Root X1 e X2. Nenhuma chave privada ou CA do ensaio foi encontrada nesses arquivos.

Emuladores do Actions com API 36 e CPU x86_64. As verificações do APK ARM64 usam `libndk_translation.so`. A matriz de apoio usa aplicativo de desenvolvimento e bibliotecas x86_64. Os testes Android Host Full rodam na JVM. Não houve execução ARM64 nativa, em páginas de 16 KiB ou no Moto G34 5G. As fontes de laboratório são locais, com perfis descartáveis.

### Instalação observada e resultado técnico

O Actions executou `:androidApp:assembleFullBenchmark` com as opções Full ARM64, verificou `apksigner`, `zipalign` (4 e -P 16), R8, Baseline Profile, minSdk 24, ausência de debug e de `REQUEST_INSTALL_PACKAGES`. A distribuição do fork mantém o atualizador interno desativado. O manifesto compilado mantém a Activity privada de ensaio desativada e não exportada. Os 11 pedidos de permissão conferem com a beta.12 após substituir o pacote. As seis autoridades de providers são próprias de cada instalação e não colidem. Os cinco elementos de dados de intents são equivalentes, com os esquemas https, nuvio e stremio. As aberturas de séries foram dirigidas ao pacote. O seletor de links do sistema pode oferecer ambos. Não havia atalho estático declarado nem foi verificada a migração de atalhos fixados.

Em duas instalações descartáveis a beta.12 recebeu UID 10222 e a beta.13, 10223. As duas abriram e mantiveram separados os arquivos de ensaio e a preferência de DNS. Os controles 163, 165, 166, 167, 168 e 169 também foram instalados com UIDs próprios. Conferi o mesmo SHA-256 no APK baixado e no arquivo instalado. A instalação do leitor de áudio e as alterações de confiança para HTTPS de laboratório ocorreram só nos emuladores descartáveis. Nenhum desses componentes auxiliares faz parte do ZIP.

| Verificação | Resultado |
|---|---|
| [Empacotamento e integridade](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49779788441/job/153359741010) | Aprovado em 2 h 16 min 22 s |
| [Apoio x86_64](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49779788441/job/153359741414) | Coleta em 18 min 40 s. Uma célula e o cenário de documento falharam. Duas repetições posteriores passaram |
| [Aceitação técnica independente](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49779788441/job/153444383047) | **Falhou** em 5 s. Os três registros de falha em [acceptance.json](beta13/acceptance.json) se referem ao HEVC local |
| Disponibilidade | ZIP de teste disponível. A execução geral é vermelha e não certifica a reprodução integral |
| [Medições](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49779788441/artifacts/17003351499) | Até 15/01/2027 às 10h10min05s de Brasília |
| [Capturas principais](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49779788441/artifacts/17003406548) | Até 16/03/2027 às 07h53min47s de Brasília |

A primeira compilação [7c6f7ba9](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49775350347) foi substituída por causa da chamada de UI do MPV. O link no início identifica a revisão corrigida. Os commits posteriores a 9e4a7936 alteram testes, CI, evidências e este relatório. Não modificam o código de distribuição. O [índice completo](beta13/execucoes.json) inclui também as tentativas ruins, os hashes das revisões, a duração de cada job e os prazos dos artefatos em Brasília. Os links de artefatos podem exigir login no GitHub.

## Matriz de requisitos

| Área | Estado | Evidência e limite |
|---|---|---|
| 1. Referências, branch e versão | Aprovado | Controle original e ambos os manifestos conferidos |
| 2.1. Medição | Parcial | Igualdade em fonte completa, incluindo reabertura. Persistem respostas sem leitura correlacionável em cancelamento e lotes pendentes na morte forçada |
| 2.2. Persistência e escopo | Parcial | Formato antigo, interrupção de escrita, listas, limpezas e perfis exercitados. Sem todos os cenários de falha física e concorrência |
| 2.3. Transportes | Parcial | HLS e torrent privado medidos com comparação. Outras rotas têm comprovação de reprodução ou testes de lógica |
| 3.1. HEVC integral | Falhou no critério estrito | Transição após 4003, passagem por 04:07 e EOF. Relógio nativo ausente perto do fim em parte das leituras |
| 3.2. Legendas | Parcial | 40 aberturas, ASS visual e controles negativos comprovados. PT-BR do episódio original pendente |
| 4. TV | Parcial | Studio A/B, logos, identidade, páginas repetidas, Favoritos, Recentes e perfis. Sem confirmação dos dois serviços privados |
| 5. Notas | Parcial | Dois títulos reais, quatro cartões e contrato de prioridade testados. Tapframe indisponível na sonda |
| 6. Revisor | Aprovado nos controles executados | Dez omissões pedidas e 13 controles extras detectados. Verificação técnica independente manteve a falha |
| 7. Regressões | Parcial | Host sem falhas, 80 aberturas por rodada e matriz TCL abaixo. Limites de aparelho, desempenho e rotas |
| 8. Instalação independente | Aprovado | APK ARM64 único, verificação no Android e novo download. Atualização por cima não executada |
| Moto G34 5G e serviços privados | Não executado | Sem o aparelho ou sessões privadas autorizadas no ambiente |

### Host e revisor

O [controle com os casos mínimos](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49774055382) executou 2.890 testes, com cinco falhas antes das correções. Foram reprodução da mesma nota em cartões diferentes, colisão de numeração, descarte de temporada válida por linha danificada, reordenação por confirmação antiga e intervalo sem data segura lançado no dia final. Todos passaram na candidata. Comparei os nomes com [a lista original](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49661287291/artifacts/16946669953). A beta.13 teve 2.894 testes distintos, 2.884 preservados, dez novos, nenhum removido, ignorado, falho ou com erro. A [diferença nominal](beta13/testes.txt) registra os dez. Dois testes existentes mudaram. O de P2P exige reestabelecer a referência ao voltar de intervalo compartilhado e o de HTTP verifica Sempre permitir no pacote 171.

O [teste do revisor](../.github/scripts/test-review-playback.py) parte de uma base sintética sem falhas. Detectou a ausência de uma das 40 células, codecs, tentativa HLS, dados de recuperação de live além de PASS, tempos SRT, amostras de startup, primeiro áudio e quadro, recuperação, imagem e sequência de troca. Detectou também identidade ou hash trocados, erro no controle, tier errado, vínculo ausente, tempo insuficiente, congelamento, ASS invisível, duplicata, JSON inválido, timeout, áudio ausente e sucesso direto no lugar de recuperação. A correção de rótulo histórica se restringe a b5e24957 com as 80 observações conferidas. A beta.11 histórica é e587f98c3be77299605785fee2694bd6bb64d855. A nova revisão dos arquivos da beta.12 também aponta falta de imagens distintas suficientes em tierRemote, sem alterar os originais.

## Abertura HLS e recursos

No mesmo emulador, alternância 12–13–13–12. Por versão foram 20 aberturas após parar o processo e 20 com ele aquecido, sem limpar o cache. As 80 atingiram o marco. Os tempos começam na sonda de reprodução. Não representam o tempo desde o ícone do launcher. Cada célula traz mediana / p95 pelo posto superior / máximo. CPU equivale a tempo do processo dividido por tempo corrido. [Amostras](beta13/startup-samples.txt) · [Tempos](beta13/startup.jsonl) · [Identidade instalada](beta13/package-samples.txt)

| Versão | Condição | Ponto HLS (ms) | 1º quadro (ms) | 1º áudio (ms) | CPU (%) | PSS (KiB) | Java (KiB) | Nativa (KiB) |
|---|---|---|---|---|---|---|---|---|
| beta.12 | Frio | 3521,5 / 3526 / 3527 | 290 / 313 / 321 | 511,5 / 547 / 574 | 24,44 / 25,11 / 25,37 | 117274 / 117920 / 123255 | 31360 / 31660 / 31776 | 23314 / 23500 / 23528 |
| beta.13 | Frio | 3523,5 / 3532 / 3532 | 296 / 340 / 344 | 519 / 555 / 561 | 24,24 / 25,5 / 26,22 | 117433,5 / 117947 / 118188 | 31696 / 32152 / 32180 | 23292 / 23496 / 23584 |
| beta.12 | Quente | 3275,5 / 3517 / 3517 | 199 / 232 / 258 | 405,5 / 447 / 451 | 20,47 / 22,07 / 24,19 | 111208 / 131642 / 132396 | 18848 / 21432 / 22424 | 23074 / 23388 / 23616 |
| beta.13 | Quente | 3274,5 / 3515 / 3531 | 214 / 237 / 242 | 414,5 / 463 / 468 | 19,88 / 21,72 / 23,84 | 109216,5 / 134899 / 143350 | 18506 / 22304 / 33560 | 22622 / 23276 / 23296 |

O marco frio subiu 2 ms e o quente caiu 1 ms na mediana. Áudio e quadro quentes tardaram mais 9 e 15 ms. A mediana de PSS quente caiu 1.991,5 KiB, enquanto o p95 cresceu 3.257 KiB e o máximo cresceu 10.954 KiB. A cauda de memória merece observação, especialmente no heap Java. Os números históricos de 396,5 / 605 / 3.534,5 ms no frio e de 3.281,5 ms e p95 de 132.110 KiB no quente são de outro emulador.

[Repetição de 80 aberturas com I/O](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49831952934) · [Leituras por processo](beta13/io.jsonl). Confirmei o PID em cada abertura e não houve timeout. `write_bytes` vem de /proc e inclui toda a atividade do processo no intervalo. Os eventos de GC correspondem às mensagens visíveis no log. A ausência de mensagem não prova ausência de coleta. A sonda de abertura não fornece descartes e buffering individualizados nesse intervalo.

| Versão | Condição | Escrita em B | Marco 2,6 s em ms | Mensagens GC |
|---|---|---|---|---|
| 12 | Frio | 32.768 / 36.864 / 40.960 | 3.526,5 / 3.794 / 4.360 | 0 |
| 13 | Frio | 30.720 / 49.152 / 53.248 | 3.527 / 3.828 / 3.875 | 0 |
| 12 | Quente | 61.440 / 143.360 / 143.360 | 3.277 / 3.289 / 3.294 | 2 |
| 13 | Quente | 86.016 / 147.456 / 147.456 | 3.282,5 / 3.517 / 3.538 | 1 |

Na repetição, o primeiro quadro quente subiu de 205 para 213 ms e o áudio de 410,5 para 422 ms na mediana. O aumento de 24.576 B na mediana de escrita quente não pode ser atribuído integralmente ao medidor. O controle isolado da TV está abaixo. Faltam perfis de carga ociosa prolongada, GC completo e detalhes frios/quentes em hardware nativo.

## TV, consumo e notas no APK instalado

[Dados e capturas em português](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49784059786). O arquivo `inputs.txt` identifica o ZIP, o commit e os APKs. O teste conferiu o SHA-256 da instalação com o arquivo baixado antes de abrir a tela.

| Canais | Favoritos | Recentes |
|---|---|---|
| ![Canais do Studio A](beta13/canais.png) | ![Apenas o canal marcado](beta13/favoritos.png) | ![Canal após reabrir](beta13/recentes.png) |

Studio A e Studio B são duas instalações de ensaio com o mesmo ID de manifesto e IDs de canal sobrepostos. B devolveu 503 enquanto A exibiu a lista. O botão estrela manteve a lista de consultas a streams vazia até o toque para reproduzir. O canal `station0` abriu `videoY` segundo o contrato, continuou `station0` no registro e não deixou URL no arquivo. Após reabrir, o histórico e Recentes tinham A, com 3.697.847 B em Canais e 14.953 ms assistidos. A imagem laranja de A e a verde de B vieram dos servidores de teste. C tinha logo quebrado e pôster válido. I e K sem imagem exibiram iniciais. O cartão mantém proporção e usa cache associado ao perfil, origem, canal e imagem. A imagem de um favorito pode depender de reencontrar o item no catálogo, especialmente fora da primeira página ou sem conexão.

| Seleção de origem | Esportes após a repetição | Largura de 320 dp |
|---|---|---|
| ![Origens disponíveis](beta13/origens.png) | ![Terceiro canal carregado](beta13/pagina-2.png) | ![Tela estreita](beta13/tv-600x1335-1.0.png) |

Após recuperar B e selecionar Esportes, as páginas B/D, B/D, F e vazia avançaram sem duplicar os dois primeiros canais. Há limite de concorrência de três consultas, tratamento de página repetida, busca por termo exigido e seleção explícita quando há mais de um vídeo ou o resolvedor pertence a outra instalação. O hash de origem depende da URL de instalação e do ID do manifesto. Uma troca de URL pode tornar o favorito indisponível. A referência antiga não é redirecionada pelo nome.

Capturei 320, 360 e aproximadamente 412 dp, fontes 1,0, 1,3 e 1,5, paisagem e tablet. A grade recarregou durante mudanças de configuração. As capturas mostram a navegação flutuante. Falta validar integralmente TalkBack, contraste, gestos, todas as barras, busca global, persistência de rolagem em cada retorno, busca exigida em provedor real, catálogos sem streams, imagens privadas expiradas e eventos de troca de conta. BestCine e Fênixtv continuam sem ensaio autorizado de seus contratos privados. Os testes Studio não representam esses serviços.

| Aplicativo | Perfil | Visita expandida |
|---|---|---|
| ![Aplicativo nesta semana](beta13/app-semana.png) | ![Janela de 12 meses](beta13/perfil-movel.png) | ![Dados da última visita](beta13/expandido.png) |

As duas visões estão em Perfil → Rede → Consumo de internet. O total do UID inclui outros usos do aplicativo e a série por perfil acompanha corpos observáveis. Somá-los duplicaria tráfego. No exemplo, 3,70 MB é parcial porque o envio HTTP é indisponível. O painel informa dias sem medição. Em 16/12/2026, as três janelas começam em 14/12/2026, 17/12/2025 e 01/01/2026. Uma janela móvel pode abranger partes de 13 meses civis. A lista de dez conteúdos fica fora do filtro de período.

### IMDb por episódio

| Halo E1 | Halo E2 | Os Anéis do Poder E1 | E2 |
|---|---|---|---|
| ![Contact](beta13/series-52814-1.png) | ![Unbound](beta13/series-52814-full.png) | ![A Shadow of the Past](beta13/series-84773-1.png) | ![Adrift](beta13/series-84773-full.png) |

| Série e temporada | ID do episódio | Nota observada | Provedor efetivo no APK |
|---|---|---|---|
| [Halo](https://seriesgraph.com/api/shows/52814/season-ratings) T1 E1 | tt8631904 | 7,7 | SeriesGraph |
| Halo T1 E2 | tt8631908 | 7,1 | SeriesGraph |
| [Os Anéis do Poder](https://seriesgraph.com/api/shows/84773/season-ratings) T1 E1 | tt9788618 | 7,3 | SeriesGraph |
| Os Anéis do Poder T1 E2 | tt10582302 | 7,3 | SeriesGraph |

As fichas controladas usam IDs dos episódios reais. Consultei os valores públicos pelo ID e comparei as quatro linhas com o diagnóstico do aplicativo e as capturas dos cartões. O diagnóstico informa provedor, temporada, número e presença de ID na linha. Sozinho, ele não prova qual critério decidiu um caso ambíguo. As sondas locais do Tapframe tiveram HTTP 503. O SeriesGraph respondeu HTTP 200. Não há notas fixas no produto nem chave pessoal nova. O aplicativo exibe a primária disponível e usa a secundária apenas nas lacunas. O mapeamento reserva primeiro IDs e depois numeração segura. Data sozinha só pode usar linha ainda livre e inequívoca. Há uma chave por par de temporada e episódio, portanto dois cartões com esse mesmo par e identidades incompatíveis ficam sem selo.

Uma linha defeituosa ou uma temporada sem episódios não descarta o restante de um JSON legível. Contagens explícitas de zero votos IMDb, dados inválidos e falhas não viram nota geral. O cache separa origem, série e escopo do usuário, compartilha chamadas em curso e respeita a espera indicada pelo servidor. Há nova oportunidade ao consultar após a expiração. A mudança de perfil invalida a apresentação antiga. Não se garantiu atualização contínua com a tela parada, cancelamento imediato de toda chamada compartilhada, todas as falhas 429/503 de ponta a ponta ou ausência de salto em toda combinação de tema, lista, carrossel e perfil.

O contrato congelado de Halo em `EpisodeRatingFallbackTest` preservou 7,7 de Tapframe para E1 diante de 6,0 da secundária e completou E2 com 7,1 do SeriesGraph. Duas consultas usaram uma chamada por provedor no cache. O teste de compilação confirmou as duas bases HTTPS, as entradas incrementais e a propriedade vazia. O [registro sanitizado](beta13/notas.txt) mostra os provedores do teste no emulador. Nesse teste o segundo perfil convidado abriu vazio e o retorno ao primeiro preservou os dados. Não foi simulada uma conta paga.

## Consumo e persistência

[Resultados por modalidade e por versão](beta13/consumo.json) · [Reconciliador](../.github/scripts/analyze-usage.py) · [Falha e recuperação de escrita](beta13/persistence.jsonl) · [Custo da medição](beta13/meter.jsonl)

### O que explica a diferença

A [série antiga](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49686405532/artifacts/16949159109) registrou 92.446.175 B previstos e 75.491.929 B no perfil. O desvio de 16.954.246 B (18,3396%) não identifica a causa. O servidor somava o tamanho antes da escrita e faltava o que foi lido no cliente. Não é possível atribuir retroativamente aqueles 19 déficits a disco, rede ou cancelamento. A nova rodada do controle variou conforme a saída e a janela da leitura. Não apliquei fator de correção.

Repeti `ABCDEFGHIJKBABCDEFGHIJKLE` com dois catálogos e IDs sobrepostos. Cada linha representa 25 seleções dentro de um job com o controle instalado antes da candidata. Na coluna do controle, B e E pertencem ao seu próprio tráfego. As respostas dos dois APKs podem terminar em pontos diferentes. Somente a candidata tem a nova sonda no cliente.

- A registra o tamanho de cada resposta planejada, incluindo a faixa pedida. B soma blocos cuja escrita retornou no servidor. A contagem é protegida e cada requisição pertence a uma rodada e passo determinados.
- C soma leituras dos corpos observados ao chegar ao fim ou fechar a resposta no interceptor de rede, antes do cache e da ponte local. A origem HLS serviu bytes sem compressão adicional. D registra o total aceito por visita. A sonda externa do emulador preserva marcos de 128 KiB e a leitura após fechamento. Os arquivos de cada ensaio incluem `server.jsonl`, `sessions.jsonl` e as sequências de eventos com relógio monotônico e IDs descartáveis.
- E é o aumento do total persistido da categoria, inclusive para conteúdos que saíram da lista. Nas visitas confirmadas verifiquei também o valor da visita. A coluna final traz a quantidade de sessões com C, D, E e a leitura posterior iguais. A leitura posterior do roteiro histórico antecede a próxima parada forçada. A linha de fonte completa faz uma reabertura a frio por passo.

| Ensaio | B → E da beta.12 | A da beta.13 | B | C | D | E | Iguais |
|---|---|---|---|---|---|---|---|
| [7 s, Home, 6 s](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49784025925) | 92.446.175 → 81.080.447 | 92.446.175 | 92.446.175 | 92.446.175 | 92.446.175 | 92.446.175 | 25 |
| [Voltar aos 7 s](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49784048568) | 62.347.939 → 59.438.691 | 57.932.947 | 57.932.947 | 55.660.261 | 55.660.261 | 55.660.261 | 25 |
| [Home, retorno e saída](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49784085147) | 92.446.175 → 92.446.175 | 92.446.175 | 92.446.175 | 92.446.175 | 92.446.175 | 92.446.175 | 25 |
| [Troca aos 3 s](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49784096897) | 31.413.479 → 27.610.352 | 23.295.263 | 23.295.263 | 19.090.455 | 19.090.455 | 19.090.455 | 25 |
| [Fonte completa e reabertura](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49789492879) | 92.446.175 → 87.923.676 | 92.446.175 | 92.446.175 | 92.446.175 | 92.446.175 | 92.446.175 | 25 |
| [Parada forçada](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49784109098) | 31.154.164 → 21.629.133 | 32.564.791 | 31.367.835 | 28.492.373 | 28.492.373 | 27.221.969 | 13 |

**Encerramento normal.** Em fonte completa houve 525 respostas correlacionadas, 25 sinais de fim e 25 reaberturas corretas. Só 17 leituras imediatas já tinham o total final. Em Home com retorno foram 25 sinais de fim. No roteiro histórico a sessão estava aberta ao ler, e matar o processo na iteração seguinte sinalizou interrupção. Nos cinco roteiros sem morte durante o clipe, ambas as listas e origens conferiram em cada passo e terminaram em E, L, K, J, I, H, G, F, D, C. O teste de limpezas abaixo separa as duas listas.

**Cancelamento.** Em Voltar, 304.138 B da diferença B − C pertencem a três corpos parcialmente lidos. Outros 1.968.548 B estão em 11 respostas sem fechamento observado pelo cliente. Em 24 visitas houve sinal explícito de fim. Na visita 9 o arquivo continuou marcando atividade após o limite de observação. Na troca rápida, 4.204.808 B pertencem a 24 respostas sem correspondência e houve 25 fins de visita. Os dois jobs falharam na correlação estrita. O total com leitura documentada não perdeu bytes entre C, D e E. Não há evidência para cobrar os bytes só escritos no socket ou para afirmar que todos os corpos sem fechamento tiveram leitura zero.

**Interrupção abrupta.** Com atrasos programados de 0,3, 1,75, 3,2, 5,7 e 8,5 s e servidor desacelerado, ocorreram 18 cancelamentos na candidata. Ficaram 1.196.956 B entre A e B, 2.875.462 B em 24 respostas sem leitura final correlacionável e 1.270.404 B entre o último D observado e o aumento do total confirmado. Houve leitura observável em 23 passos. Dez tiveram saldo observado fora do total, incluindo tentativas sem início confirmado. O pior foi 196.272 B. Do último commit ao último marco pendente decorreram 10 a 367 ms. A primeira escrita do processo seguinte delimita superiormente esses intervalos em até 1.120 ms, já incluindo o reinício. A parte entre o último evento e a morte é desconhecida. Nenhuma das 25 reaberturas em cada versão reduziu ou duplicou o total confirmado antes de reabrir. A candidata confirmou 20 visitas e o controle 19. As aberturas interrompidas antes de confirmar não devem entrar à força no histórico. O campo de interrupção é cumulativo no perfil. A soma não constitui medição de franquia.

### Como o aplicativo salva e recupera

A sessão identifica o dono no início, o conteúdo pela chave e a visita por geração de abertura. O identificador de visita sobrevive à troca de motor quando a geração é conservada. Um transporte aberto impede o descarte pelo limite das listas. Há fases ativa, em finalização e encerrada. A gravação usa uma fila fora do player, lotes por 512 KiB e tempo, agrupamento de 160 ms, verificação periódica a cada 2 s e descarga na mudança de ciclo. `AtomicFile` conserva os contadores e as listas na mesma versão. O código confere a leitura antes de publicar e evita regravar estado idêntico. Uma leitura irrecuperável do arquivo inicial mantém o original e tenta um arquivo separado. Um evento de falha de armazenamento ativa o aviso de medição parcial.

A [prova de persistência](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49784437175) reabriu o formato antigo com um favorito e 3.697.847 B. Uma obstrução no arquivo temporário impediu o avanço da sequência 3 durante a reprodução. Depois de liberar a escrita, a sequência 10 tinha 7.395.694 B e duas visitas. Uma substituição parcial deixou os mesmos totais. Limpar histórico manteve os dois Recentes. Reiniciar a medição do app zerou a série do UID sem tocar no perfil. Apagar o consumo do perfil conservou os dois canais recentes e o favorito. Limpar Recentes manteve o favorito. O teste simulou falha de criação e interrupção de escrita, sem esgotar o disco. O APK principal também abriu um segundo perfil convidado vazio e recuperou o primeiro. O host exercitou 21 visitas sucessivas, bytes atrasados e recuperação idempotente. Permanecem sem prova simultânea 17 transportes abertos, armazenamento realmente cheio, todas as alternâncias de conta com eventos em trânsito, exclusão de perfil e rotação combinada com recuperação.

O UID usa `TrafficStats`, UID, boot, tempo monotônico e referência persistida. As mudanças de rede e VPN têm categoria indeterminada. Intervalos do UID com data ou fuso ambíguos vão para o saldo sem data, preservando o conhecido. Os incrementos do player são agrupados por dia local. O host cobre calendário, reinício e regressão de contadores. O comportamento com relógio e fuso mudando durante mídia real permanece parcial. Não solicitei acesso amplo de uso nem combinei `NetworkStatsManager` com a série existente. Não há validação independente desse segundo serviço.

O interceptor mede o corpo remoto efetivamente lido, sem adicionar o comprimento anunciado, o cache ou a cópia da ponte. HTTP sem upload conhecido fica parcial. A prova byte a byte foi com HLS. As demais rotas que tocaram, como DASH, Range, áudio separado, legendas e AES, não tiveram todas a mesma auditoria de consumo. RTSP, Usenet, MPV direto, rede doméstica, legenda externa de arquivo offline, rotas nativas e aplicativo externo continuam sem garantia de atribuição completa por item.

### P2P e custo

A simulação de 1.080 MB recebidos e 120 MB enviados produziu 1,20 GB. O primeiro acumulado após concorrência vira nova base. No [torrent privado do APK](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49796529539), índice 1 do arquivo correto, houve 315 amostras da geração 2. O motor registrou 241.957.877 B de payload, 241.762.129 B verificados e 138.391.216 B entregues localmente. O total persistido e reaberto foi 241.957.877 B. Upload desligado, taxa de envio observada zero e TX salvo zero. A marca parcial foi preservada. O primeiro estado anterior à ativação não era exclusivo. Não se mediu envio posterior, concorrência real de dois torrents ou tráfego de pares externos.

Na [primeira tentativa](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49784132953), a sonda de 4 s da Activity perdeu quase toda a série porque a amostragem do player reiniciava a janela a cada 3,5 s. Passei a ler os contadores periódicos do motor. Na [segunda](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49792424163), os 214.957.045 B conferiram, mas a posição recuou de 294.289 para 291.969 ms enquanto o áudio avançava. O resultado estrito continua reprovado nessa tentativa. Na última, a posição passou de 247.106 a 548.196 ms sem nova parada. Essa variação merece acompanhamento.

No [comparativo de custo](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49784161746), a ordem foi ligado, desligado, desligado, ligado no mesmo APK. O controle só é ativável por arquivo privado de emulador. O medidor ficou ligado na distribuição. As duas passagens ativas registraram 29 e 31 gravações de 22.455 e 29.756 B somados, com PSS de 103.330 e 111.898 KiB. As inativas tiveram zero gravações do medidor e PSS de 109.975 e 112.631 KiB. Tempo até a lista pelo UIAutomator em ms, na mesma ordem, 6.163, 4.435, 4.330 e 4.443. A primeira entrada fria pesa na diferença. A amostra é pequena e não isola o custo de todo o catálogo nem a latência em aparelho real.

## Vídeo e áudio

[Recuperação por amostra](beta13/recovery-samples.txt) · [Amostras de tela](beta13/display-samples.txt) · [Resultados integrados](beta13/integrated-results.txt) · [Comparação pareada](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49784014487/artifacts/17002660561)

### O L150 chegou ao fim?

Chegou ao EOF após o erro Media3 4003, com a mesma mídia e a tentativa libmpv ligada à sessão inicial. **A continuidade integral de áudio e imagem não está certificada.** No job de distribuição o último relógio válido foi 1.433.489,5 ms, com a posição em 1.433.475 ms. A partir de 1.433.559 ms houve nove amostras nativas sem `audio-pts` antes do EOF. O ponto avaliado em 1.433.975 ms falhou com uma leitura ausente e zero paradas. O EOF veio em 1.434.141 ms. O áudio estava selecionado (aid 1). O MPV informou zero descartes do decodificador na janela terminal. O contador de saída atingiu 6.103 no ponto avaliado. Nenhum relógio ausente foi substituído pela posição.

A referência histórica registrou 402 amostras e 12.833 descartes na beta.12. A [repetição histórica H150](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49686232500/artifacts/16948724288) cobria outro tier. Não recuperei o MKV histórico de hash c0810812…58e1cf. O ensaio pareado gerou uma vez o MKV Main 10 L150 `hvc1.2.4.L150.90`, 1920 × 1080, 24 fps, yuv420p10le, AAC LC e SRT. Os quatro arquivos instalados nas duas versões tinham SHA-256 `0623a3564f9a0be9191ed5af2fe3e4b89b5118e9e858c72ec52f24824d6ff4cc`. O job de distribuição gerou separadamente `454e4bda8b3a76f068f2fc6960fc40de0b58622a1401406eebd9245cd8fab2c8`. Nenhum par mistura hosts.

No arquivo pareado o vídeo dura 1.434,183 s e o áudio 1.434,021 s. Nos pacotes terminais do ffprobe o maior PTS de vídeo é 1.434,142 s e o de áudio 1.433,984 s. O SRT termina em 4:09. O fim mais curto da faixa de áudio não explica sozinho a perda antecipada do relógio. O sinal `video-pts` nativo também não estava disponível. A estimativa de quadro da API é uma estimativa. A apresentação foi amostrada separadamente por capturas da superfície e variação da imagem central. A duração da drenagem e o timestamp exato de apresentação do último quadro continuam sem medição independente.

### Par integral e inversão de ordem

Mesmo emulador por quatro passagens. Host AMD EPYC 9V74, 4 vCPUs, hipervisor Microsoft, KVM disponível, GPU do emulador em software, estado térmico inicial 0. Dependências Media3 1.8.0 e mpv-android-lib 0.2.1. No cenário de recuperação o player inicia com Media3 e usa libmpv em software após a falha. A bateria de apoio com modos forçados é separada. O ensaio no host compartilhado inclui leitura de recursos a cada 30 s e capturas mais frequentes no fim. Carga de outros locatários e temperatura real do processador não são conhecidas.

Cada execução teve 408 registros MPV, 47 capturas periódicas e passagem natural por 04:07. Para os relógios usei o módulo da diferença entre posição e áudio MPV válidos após iniciar. PSS e diferença seguem mediana / p95 / máximo. O delta de descarte compara o primeiro e último contador de saída válidos na mesma geração. Não houve reset nessas quatro passagens.

| Ordem | Versão | Critério no ponto final | Diferença (ms) | Ausentes após iniciar | Δ saída | PSS (KiB) | Imagens centrais distintas / 47 |
|---|---|---|---|---|---|---|---|
| 1 | 12 | Falhou | 8 / 37 / 4.367 | 1 | 319 | 265.425 / 272.438 / 275.637 | 34 |
| 2 | 13 | Falhou | 9 / 37 / 49 | 1 | 0 | 264.249 / 265.575 / 265.854 | 39 |
| 3 | 13 | Passou no ponto | 9 / 36 / 45 | 0 | 0 | 258.342 / 259.782 / 266.262 | 39 |
| 4 | 12 | Falhou | 9 / 37 / 48 | 1 | 0 | 263.711 / 264.950 / 265.035 | 38 |

Na ordem invertida as duas versões tiveram zero descartes. Não se sustenta uma redução garantida. Na terceira passagem o ponto foi coletado em 1.433.475 ms enquanto o relógio ainda existia. A sonda de maior frequência encontrou seis leituras sem áudio antes do EOF, contra oito na segunda. A contagem nativa de descarte do decodificador na candidata terminou em zero nas duas. A beta.12 não instrumentava esse contador. No arquivo de distribuição houve 401 amostras MPV, incluindo as posições 243.648 e 247.481 ms. O erro é reproduzível na leitura final, com variação da fase de amostragem. Alterar o decodificador, a resolução ou a faixa para obter resultado melhor teria descaracterizado a comparação.

### Observação independente

No [teste curto de marcadores](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49788012932), a saída Android foi analisada por um utilitário externo exclusivo do AVD. O teste só grava amplitudes das frequências sintéticas e horários. No controle positivo a mudança de 440 para 880 Hz foi detectada em 28 amostras do tom final, com sobreposição temporal em duas capturas verdes. O áudio naturalmente curto e o silenciamento antecipado não produziram 880 Hz. No congelamento, o sinal avançou, com 30 amostras do tom de 880 Hz, mas a imagem permaneceu idêntica. O monitor PulseAudio do Linux ficou silencioso até no controle positivo e foi descartado como observador.

No [primeiro L150 com observador Android](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49794520232) detectei 526 grupos de pulsos. Houve lacunas de até 20,159 s no próprio observador em segundo plano. O teste estrito também falhou. O utilitário foi alterado para trabalhar em primeiro plano apenas no emulador. Nenhuma permissão de áudio foi acrescentada ao Mobile.

Na [repetição em primeiro plano](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49831528092) o Visualizer do Android detectou **1.434 grupos de pulsos de 440 Hz**, o total esperado. O arquivo sintético emite um pulso nos primeiros 100 ms de cada segundo e silêncio no restante. A saída da mixagem do emulador confirma inclusive o pulso final. Não mede o alto-falante físico nem permite detectar uma interrupção durante o silêncio previsto.

Para conferir os [28.065 registros](beta13/audio.csv), subtraia 183.076 da primeira coluna para obter o tempo em ms no Android. As duas seguintes são as amplitudes de 440 e 880 Hz multiplicadas por 100. Considerei a primeira amplitude ≥ 50 e superior a quatro vezes a segunda. Iniciei um novo grupo após mais de 300 ms sem detecção. O maior intervalo entre leituras foi 125 ms. Entre inícios de pulsos, o mínimo foi 949 ms, a mediana 991 ms e o máximo 1.047 ms. O primeiro surgiu em 83.520 ms e o último entre 1.516.511 e 1.516.613 ms.

No [registro nativo](beta13/fim.txt), a última leitura de áudio válida foi 1.433,429 s em 1.516.951 ms. A primeira ausente ocorreu em 1.517.024 ms, 626 ms antes do EOF em 1.517.650 ms. A posição final foi 1.434.141 de 1.434.183 ms. Houve avanço da imagem entre as duas primeiras capturas e o player exibiu o fim na terceira. Os horários aproximados de solicitação usam a diferença final entre os relógios de 183.094 ms, com variação de 18 ms ante a inicial e latência adicional de captura. Não identificam o instante exato de apresentação de cada quadro.

| 1.516.962 ms | 1.517.498 ms | 1.518.226 ms |
|---|---|---|
| ![Linha diagonal antes do fim](beta13/fim-1.png) | ![Linha em outra posição](beta13/fim-2.png) | ![Controles em 23:54 de 23:54](beta13/fim-3.png) |

O [ensaio completo](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49831528092/artifacts/17018628470) preserva a reprovação estrita de `tierLocal` por uma leitura ausente e zero paradas. O erro 4003 surgiu em 515 ms, a troca em 2.929 ms e a confirmação de avanço A/V em 10.003 ms. Nos pontos válidos, a diferença absoluta A/V teve mediana, p95 e máximo de 10, 38 e 580 ms e o PSS de 265.920, 267.188 e 269.764 KiB. O descarte de saída avançou de 41 para 354, com zero no decodificador ao fim. Essa execução isolada em Xeon 6975P-C gerou outro L150 com SHA-256 `939c5544b45fe1b319533aa6098ecee8fd63ed2bcd9b6deb27956fb71962d7ca`. Ficou fora da comparação pareada.

### AVC e recuperação nas demais rotas

O [AVC integral](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49785747066) atravessou 04:07 e terminou em 1.400.041 ms por Media3 diretamente. Foram 65.622 buffers de áudio e 33.581 quadros informados pelo motor, 13 descartes e 38 imagens centrais distintas em 46 verificações. Não ocorreu troca de motor nessa passagem. Nos [testes isolados](beta13/codec-results.txt), AVC, HEVC de 8 bits e E-AC-3 passaram por arquivo e Range por cerca de um minuto após 247 s. O Main 10 H150 isolado falhou com 4003 no controle e na candidata. A compatibilidade de cada formato por mais de cinco minutos em todas as combinações de transporte não foi estabelecida.

Abaixo, `screen` representa H150 e `tier` representa L150. No teste de recuperação, o marco A/V é o primeiro par com avanço detectado na comparação de amostras. Não mede a latência do primeiro som no alto-falante. A rota remota L150 faz uma busca em execução e salva a posição para `tierSaved`. A janela de E-AC-3 é reduzida. O teste do arquivo integral e as passagens iniciadas em 247 s são independentes.

| Caso | Resultado | Alvo → retomada → último ponto (ms) | Erro → troca → A/V (ms) | Leituras ausentes | Paradas | Descartes finais | Imagens distintas / amostras |
|---|---|---|---|---|---|---|---|
| screenLocal | PASS | 247000 → 247022 → 547988 | 213 → 1382 → 6778 | 0 | 0 | 1203 | 9 / 10 |
| screenRemote | PASS | 247000 → 247022 → 548738 | 1365 → 3596 → 11261 | 0 | 0 | 1253 | 9 / 10 |
| screenRedirect | PASS | 247000 → 247022 → 548363 | 1865 → 4964 → 13865 | 0 | 0 | 1245 | 10 / 10 |
| screenTorrent | PASS | 247000 → 247022 → 547822 | 401 → 5662 → 12510 | 0 | 0 | 1240 | 9 / 10 |
| tierRemote | PASS | 247000 → 247938 → 251313 | 827 → 2715 → 9127 | 0 | 0 | 50 | 3 / 3 |
| tierSaved | PASS | 251313 → 251313 → 315921 | 882 → 3096 → 11753 | 0 | 0 | 310 | 3 / 3 |
| tierTorrent | PASS | 247000 → 247022 → 548155 | 471 → 5619 → 13601 | 0 | 0 | 1372 | 10 / 10 |
| tierRedirect | PASS | 247000 → 247189 → 548571 | 1855 → 4937 → 14864 | 0 | 0 | 1353 | 10 / 10 |
| tierEac3 | PASS | 247000 → 247106 → 311631 | 1640 → 4423 → 12401 | 0 | 0 | 333 | 3 / 3 |
| tierLocal | FAIL | 0 → 41 → 1433975 | 232 → 1412 → 6374 | 1 | 0 | 6103 | 41 / 47 |

### Legendas e testes de controle

A sonda passou a procurar o texto de cada formato. Para SRT exige a primeira legenda e sua diferença para o áudio, remoção da legenda e avanço. A observação de ASS é independente do texto exposto ao Compose. Os dez `first=-1` da beta.12 eram inconclusivos. A renderização nativa desta candidata é visível mesmo com `shown=false` no Compose.

[Superfícies do APK e controles alterados](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49784144945). Na cena cinza idêntica de 640 × 360, contei os pixels amarelos no terço superior. Os valores 0, 179, 179 e 0 acompanham o texto “Styled caption at the top” numa única linha. As posições registradas são as do player ao solicitar a captura. O intervalo original é de 2 a 18 s. As observações delimitam a exibição e a remoção, sem medir precisão quadro a quadro nas bordas.

| 958 ms | 3.250 ms | 6.541 ms | 18.708 ms |
|---|---|---|---|
| ![Antes](beta13/ass-600.png) | ![Início](beta13/ass-3100.png) | ![Ainda visível](beta13/ass-6500.png) | ![Removida](beta13/ass-18700.png) |

Sem faixa e com a faixa desligada, nenhum desses pixels apareceu. O ensaio rejeitou a ASS fora da janela (0/0/0/0), a atrasada (0/0/179/0), a persistente (0/179/179/179) e a seleção incorreta de SRT. A remoção da primeira fala do SRT eliminou a detecção esperada. O APK final também passou nas 40 aberturas, dez por modalidade. O primeiro SRT apareceu na sonda entre 1.791 e 2.125 ms, com diferença máxima de 39 ms para o áudio. O evento da sonda pode anteceder a apresentação física do texto. Na captura principal da ASS houve 0, 590, 590 e 0 pixels na mesma região. A escala da tela difere entre os dois ensaios. As aberturas curtas só cobrem o início.

Na matriz de apoio x86_64, cada rodada contém três baterias de 11 células e sete de quatro. As seis execuções ficaram registradas. O sucesso do job de coleta independe do resultado das células.

| Revisão de apoio | Matriz | Observação |
|---|---|---|
| [3eb992c2](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49774055382) | 61/61 | Aplicativo do controle com os testes mínimos novos |
| [7c6f7ba9](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49775350347) | 60/61 | `off:false` da primeira bateria. `CalledFromWrongThreadException` ao atualizar `keepScreenOn` depois da leitura nativa |
| [d4447eae](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49777606256) | 61/61 | Repetição antes da correção. Falha intermitente |
| [9e4a7936](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49779788441) | 60/61 | Primeira atualização entregue no dispatcher principal e teste de thread. Falha diferente em `original` e no teste de documentos, ambas com `ComposeRuntimeError` |
| [9e4a7936 repetido](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49780654134) | 61/61 | Documentos aprovados |
| [6531e864](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49784345526) | 61/61 | Estendi a composição inicial vazia e a desmontagem anterior à restauração às telas de ensaio original e de documentos. Documentos aprovados. Sem alteração no APK |

Os três testes locais de reprodução passaram nas seis execuções. A última verificou pausa, reprodução, seleção, atraso de cinco segundos, nova seleção, fonte HTTP tardia, estilos, concessão e revogação de documento, rotação e retomada. Isso reduz a suspeita sobre o caminho corrigido, sem excluir nova intermitência.

## Regressões TCL e DNS

[Transições registradas](beta13/transfer-samples.txt) · [Recuperação de lives](beta13/live-results.txt) · [Pacote completo de medições](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49779788441/artifacts/17003351499)

| Item | Resultado nesta revisão | Limite |
|---|---|---|
| 03 | Arquivo, busca e retomada após reinício. Documento concedido, pausa, rotação, retomada, revogação e recusa após reabrir na última execução de apoio | Combinação de velocidade, qualidade, idioma e legenda durante recriação no Moto |
| 04 | Sempre permitir antes da primeira escolha. Bloquear, Perguntar e Sempre permitir persistiram. Aceitar, cancelar e revogar passaram | Sem transferência de preferências entre pacotes |
| 05 | Media3 com cadeia HTTP/HTTPS, recursos tardios, áudio, AES, Range, MIME genérico, DASH, TS e mudança de formato na mesma URL. Zero vazamentos reportados na cadeia de laboratório. Abertura MPV e redirecionamento integrados | Falta combinação de todas as rotas com CDN e credenciais reais. A preferência de mídia não muda login ou validação TLS |
| 05A | RTSP/TCP autenticado em laboratório, vídeo e áudio com posição de 1.680 ms. Documento de teste no MPV de apoio | DRM, áudio separado, fonte externa e documentos de terceiros não têm troca universal |
| 07 | 404 breve, uma tentativa, sem recarga. 410 persistente, duas tentativas e uma recarga. Host cobre janela expirada e interrupção | Segmento tardio, 1002 e reinício de playlist não tiveram todos dois incidentes longos no ARM64 |
| 08 | Duas recuperações HLS com 60.189 e 60.238 ms, 1.443 quadros em cada e 2.836 / 2.837 buffers de áudio. DASH dinâmico, 60.244 ms, 1.443 quadros e 2.837 buffers | Os marcos de prontidão 171 / 164 / 188 ms medem a reação após intervir. A perda audível completa não foi medida nessas três janelas |
| 09 | Live integrada com duas tentativas e 5.758 ms de rebuffer. Host cobre fim legítimo e clipe curto. Seis sequências Media3 → libmpv → Media3 completas | Dupla falha de todos os formatos sob suspensão e troca física de rede pendente |
| 11 | IMDb real e simulado, capas em memória, perfis convidados, histórico e cobertura de busca e biblioteca no host | Falta varrer cada tema, perfil, sincronização remota e Continuar assistindo em serviço real |
| A11 | Testes de renovação, seleção ambígua, falha de origem e triagem de legenda. Fonte HTTP tardia, troca e atraso exercitados no apoio | Matriz real de 304, 401/403, 404/410, 429/503, expiração e avisos SubMaker/ElfHosted no episódio original pendente |
| C12 filtros | Três acessos aos filtros em reprodução, posição 77.697 ms e uma tentativa | Conferência de gestos e dimensões no aparelho |
| C12 diagnóstico | Live agrupada, histórico após reiniciar e limpeza no APK. Host com descarte tardio e limites de retenção. P2P privado teve série de payload e entrega | Cópia segura, rotação e falha P2P anterior à URL não foram todas observadas na interface |
| DNS C18 | Testes de DNS do sistema e Cloudflare, resolução de famílias, Age, falhas e invalidação. TTL 60 com Age 45 conserva 15 s no controle | Rede celular, captive portal, alternância de operadora e VPN reais pendentes |

As sequências incluem HLS, DASH, live, progressivo, dois incidentes e erro tardio. Na de dois incidentes o estágio intermediário avançou 21.000 ms antes da volta. No erro tardio, libmpv avançou 247.106 ms e o retorno avançou 60.620 ms. A ação manual e a preferência fixa também foram exercitadas. Permanecem limites na comprovação de rearmamento por 15 s de progresso saudável em todas as combinações de pausa, busca, falha e mudança de superfície.

### Tentativas preservadas

A [rodada preliminar de interface](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49780570277) capturou a aba anterior logo após o toque. O roteiro final aguarda o conteúdo de Favoritos. Os ensaios iniciais do medidor, marcadores e AVC tiveram timeout de instalação do ADB em 20 s. Aumentei somente a espera da instalação para 180 s. As primeiras tentativas de persistência tocaram na navegação flutuante sobre o canal B. Corrigi a área visível do AVD para ensaiar a escrita e mantive a ressalva de sobreposição em janelas pequenas. O índice lista as execuções anteriores e as subsequentes. Um teste anterior reprovado continua registrado mesmo quando a repetição foi bem-sucedida.

## Roteiro físico curto para o Moto G34 5G

1. Conserve a beta.12 e abra a Beta 13. Em BestCine e Fênixtv, compare origens e Esportes. Marque uma estrela, entre em um canal, volte e confira as três abas.
2. No episódio original de Dragon Ball em HEVC de 23:54, observe 04:07, faça outra retomada nesse ponto e confira o último diálogo, a última imagem e o fim. Registre eventual erro 4003 e o motor que ficou ativo.
3. Selecione PT-BR, desative e reative as legendas. Confira sincronismo após pausa, busca e rotação. Verifique que o texto pertence ao episódio.
4. Em Halo, confira as notas dos dois primeiros episódios e a preferência de ocultar episódios não vistos.
5. Com uma live ativa, alterne Wi‑Fi e dados móveis. Compare a retomada e o painel de consumo nos dois escopos. Preserve a distinção entre a medição do aplicativo e a estimativa da operadora.
