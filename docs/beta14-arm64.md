# Nuvio Plus Mobile 1.1.0-beta.14 · ARM64

A candidata parte de [96904a54](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/96904a5491ec145329c2c268249c731e17d9ee2f) da branch `android-dns-network-recovery`. O APK da [beta.13](beta13-arm64.md) foi compilado em `9e4a7936`. A comparação de código usa a ponta da branch, que também contém testes e documentação posteriores.

A referência de TV é a série [C30 a C35](https://github.com/maurotrindade77/NuvioTV-Plus-/tree/c1fab30/docs/optimization/tcl-p755) de `nuviotv-tv-p755`. O código da C35 foi compilado em `cae09594`. As regras foram adaptadas aos perfis, às preferências e ao ciclo de vida do Mobile.

## 1. Consultas aos addons

O Android compartilha o limite por protocolo, host e porta entre manifesto do addon, catálogo, metadados, legendas e fontes. Há no máximo quatro inícios por segundo em janela móvel e três requisições simultâneas até a chegada dos cabeçalhos. A consulta de fontes tem prioridade até o primeiro pedido esperar um segundo. Uma chamada cancelada deixa a fila.

Um 429 ou 503 com `Retry-After` positivo bloqueia consultas àquela origem pelo prazo informado em segundos ou data HTTP. Um 429 sem prazo válido recebe uma pausa de um segundo. Uma resposta de redirecionamento com espera positiva é interrompida. A expiração da pausa permite uma nova ação, sem disparar nova carga por conta própria. Essa política local pode aumentar a espera por vários catálogos do mesmo servidor. A fila exclui a mídia do player, DNS, imagens e serviços independentes.

## 2. Reutilização e identidade

Leitores simultâneos da mesma URL de API compartilham a resposta em andamento por perfil e modo de atualização. O último leitor cancela a chamada ao sair. A pesquisa de fontes conserva a chave por perfil, episódio, configuração das instalações e revisão da política HTTP. Para TV ao vivo, resultados concluídos duram até 30 segundos, com verificação de expiração e atualização manual. A duração para os demais tipos continua em 15 minutos.

O pacote de teste configura a leitura pública do IntroDB usada pela C32. A consulta de marcadores envolve o identificador de catálogo, a temporada e o episódio. A tela verifica o vídeo e o perfil antes de exibir a resposta. O IntroDB tem até oito segundos dentro do prazo de 15 segundos da operação. A preferência de pular abertura e as regras de capítulos, anime e cenas pós-créditos continuam disponíveis.

## 3. Continuidade e uso de mídia

Na troca manual de uma fonte HLS ao vivo no ExoPlayer, o Mobile procura o segmento correspondente ou o limite identificado pelos dois anteriores. A referência dura até 12 segundos. Na ausência de correspondência, pode conservar a distância escolhida pelo usuário até o fim da janela. Sem evidência suficiente, usa o início recomendado pelo destino.

No HLS gravado, a leitura normal de segmentos TS elegíveis permite tratar a ausência de SPS/PPS de H.264. Uma abertura no meio do vídeo pode exigir uma leitura limitada do primeiro segmento. Listas ambíguas ou grandes mantêm a verificação anterior com limite de tempo. Em HLS e DASH, somente raízes HTTPS públicas já declaradas em `Origin` ou `Referer` podem acompanhar um GET ou HEAD para um subdomínio do mesmo site na porta padrão. Credenciais e cabeçalhos privados continuam isolados.

## 4. Recuperação e diagnóstico

O 404 de segmento ao vivo e o 404 da playlist têm caminhos distintos. Para o segmento, o player preserva as duas primeiras esperas, de 2 e 5 segundos. O ajuste da terceira espera exige avanço de sequência, nova falha na mesma janela, posição recomendada, sucessores contínuos e ausência de atraso manual. Se o carregador admitir uma quarta espera nessas condições, recebe de volta os cinco segundos. A regra respeita os limites do Media3.

Para a playlist, depois de iniciada a transmissão, uma falha final de carga 404 com pelo menos cinco segundos de reserva permite programar uma consulta ao addon ativo. A espera é o maior valor entre dois segundos e a reserva menos nove segundos. A consulta exige reprodução ativa e ao menos um segundo em reserva. Compartilha o intervalo de 60 segundos com a renovação normal e tem prazo de 12 segundos. O retorno fica fora dos caches e só pode ser usado após uma falha efetiva do player. Mudança de rede, perfil, política, playlist ou comando do usuário pode invalidá-lo.

Uma fonte equivalente tem prioridade durante 15 segundos. Sem equivalente utilizável, a primeira recuperação reabre a original. Uma segunda rejeição 404 de entrada ou manifesto pode admitir uma única alternativa HTTPS da mesma instalação dentro de 30 segundos. O Mobile exige seleção automática e respeita as preferências de fallback. O diagnóstico distingue consulta, resposta, aplicação, retomada e progresso estável. Os novos eventos registram tempos, contadores e códigos, sem URLs, tokens ou cabeçalhos. O avanço de áudio ou vídeo ajuda a evitar uma falsa detecção de travamento quando a posição relativa da janela fica parada.

## 5. Reprodução local e limites

Execute `bash scripts/build-beta14-trial.sh` na raiz do repositório Android configurado. O script prepara o cliente público pelo mecanismo do projeto, roda os testes de host e monta a variante FullBenchmark ARM64 com código 172 e pacote `com.nuvio.plus.performance.beta14`. A assinatura de teste é descartável. Uma recompilação com outra assinatura exige remover a instalação de teste anterior com esse mesmo identificador. A beta.13 usa outro pacote e mantém seus dados separados.

Em aparelho, conferir instalação paralela, login e perfis, busca rápida, atualização manual, troca de rede, pausa e retorno ao vivo. Validar também legendas e áudio após trocar a fonte, episódios com pós-créditos, VOD com retomada, HEVC, MPV, PiP, reprodução externa, downloads, P2P e Usenet. Registrar os tempos de falha e retomada sem compartilhar links assinados. O teste de host não mede decodificação no aparelho, consumo ou estabilidade de um serviço de terceiros. Os limites locais não representam cotas divulgadas pelo BestCine ou garantia de aceitação pelo provedor.

### Como repetir a comparação

O [patch de controle](beta14/controle-beta13.patch) só acrescenta testes à cópia da beta.13. Os pedidos passam pelas funções reais do Mobile com MockWebServer local. Os cenários, os corpos e as sequências são iguais nas duas revisões. Cada revisão verifica as contagens esperadas para seu comportamento. O número de pedidos inclui o primeiro erro. A execução não envia pedidos ao BestCine.

```bash
controle=$(mktemp -d)
git archive 96904a54 | tar -x -C "$controle"
patch -s -d "$controle" -p1 < docs/beta14/controle-beta13.patch
touch "$controle/local.properties"
(cd "$controle" && ./gradlew :composeApp:testAndroidHostTest --max-workers=3 \
  -Pnuvio.android.distribution=full -Pnuvio.ios.distribution=appstore)
bash scripts/build-beta14-trial.sh
```

Os relatórios XML ficam em `composeApp/build/test-results/testAndroidHostTest` em cada cópia. Verifique as linhas com `requests=` nas suítes `AddonLoadComparisonTest` e `HlsParameterSetInitTest`.

### Resultados dos cenários controlados

A revisão de implementação é `04d8a80f`, com pai direto `96904a54`. No primeiro teste, a resposta permite seis leitores e proíbe armazenamento em cache. Em cada teste de pausa, o servidor A devolve o primeiro erro com `Retry-After: 60` e recebe até cinco novas consultas de recursos variados. Um servidor B, em outra porta, atende uma consulta independente. O teste de vídeo compara os mesmos bytes de uma playlist terminada e três segmentos H.264 válidos.

| Cenário | Pedidos na beta.13 | Pedidos na beta.14 |
|---|---:|---:|
| Seis leituras concorrentes dos mesmos metadados | 6 | 1 |
| Servidor A após 429 de fontes, incluindo o 429 | 6 | 1 |
| Servidor A após 503 de catálogo, incluindo o 503 | 6 | 1 |
| Servidor B em cada teste de pausa | 1 | 1 |
| Playlist de vídeo gravado e três segmentos saudáveis | 5 | 4 |
| Pedidos parciais incluídos na linha anterior | 1 | 0 |

Com 429 e 503, cinco novas chamadas foram interrompidas localmente. Com metadados concorrentes, os seis leitores receberam o mesmo conteúdo. Os casos medem comportamentos diferentes. Não se pode extrapolar essas proporções para todo o tráfego do aplicativo.

A suíte de controle concluiu 2.898 testes em 404 classes sem falhas. Inclui quatro testes acrescentados à base para a comparação. Uma execução dirigida de 54 testes da candidata passou após corrigirmos o reconhecimento do segmento e a inicialização do OkHttp no teste de cabeçalhos.

### Verificação do pacote

| Item | Resultado |
|---|---|
| Aplicativo | Nuvio Plus Mobile Teste • Beta 14 |
| Arquivo | `Nuvio-Plus-Mobile-1.1.0-beta.14-ARM64-teste.apk` |
| Tamanho | 68.395.579 bytes |
| Plataforma | Android API 24 ou superior, alvo 36, somente `arm64-v8a` |
| SHA-256 do APK | `9e12fdb2b612733bb673738d88de23c1a716b5863f0e9e72ac438aec2de17d23` |
| Certificado de teste SHA-256 | `ae048bc58a99efa12e28493fc7f8d842ac704ce12e788f008e4194699716a6fd` |

O APK foi montado em uma cópia local com o código da revisão `04d8a80f`. A configuração pública de autenticação, preparada uma vez pelo script do projeto, foi reutilizada. O `apksigner` verificou a assinatura v2 de um único signatário. O `zipalign` confirmou o alinhamento de quatro bytes. A leitura do manifesto pelo `aapt` confirmou a versão, o pacote e a arquitetura. Também conferimos a integridade do ZIP, a presença da lista de sufixos públicos e os endereços configurados do IntroDB e dos serviços de avaliações no DEX. Não há assinatura de produção ou distribuição pública.

O Android Gradle Plugin avisa que o SDK de compilação 37.1 é mais recente do que a versão testada pelo plugin. O R8 avisou sobre o provedor de resolução de endereços do dnsjava 3.6.3. A classe referenciada está na área da biblioteca específica para Java 18, em `META-INF/versions/18`. A configuração de DNS do Mobile foi preservada.

### Verificação da recuperação

A primeira execução combinada do Gradle concluiu `:androidApp:assembleFullBenchmark` e registrou três falhas entre 2.922 testes em `:composeApp:testAndroidHostTest`. A simulação de rede do processo podia ficar sem validação depois dos testes de DNS. A revisão `b321102a` isola esse estado no teste de recuperação e inclui a recusa da consulta sem rede validada e o descarte após mudança de rede. O código do APK permanece idêntico. Os oito testes de callback de rede e recuperação ao vivo passaram em sequência.

Após a correção, a repetição direta pelo JUnit e a execução independente de `:composeApp:testAndroidHostTest` pelo Gradle concluíram os mesmos 2.923 testes em 409 classes. Os XMLs finais do Gradle registram zero falhas, zero erros e zero testes ignorados. Todos os 2.898 pares de classe e nome de teste da execução de controle estão presentes na execução final. São 25 casos adicionais. A [tabela por classe](beta14/resultados.csv) consolida as duas execuções. Os números da tabela de pedidos foram confirmados nos XMLs de ambas.

### Escopo da adaptação

O pacote prioriza os controles de tráfego e a recuperação de mídia aplicáveis ao Android Mobile. O player conserva a navegação por toque, os motores e os controles de reprodução do Mobile. Os limites de memória e buffer da TCL, as telas de foco do controle remoto e a rede paralela de vídeo progressivo da TV não foram transplantados. Nos cabeçalhos, a adaptação limita o compartilhamento a raízes públicas do mesmo site. A retomada HLS usa referências de segmentos já carregadas e não baixa conteúdo adicional para comparar imagens. O build iOS, a reprodução em celular físico e o funcionamento de serviços de terceiros permanecem sem verificação nesta rodada.
