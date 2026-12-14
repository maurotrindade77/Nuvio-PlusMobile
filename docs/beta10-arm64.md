# Nuvio Plus Mobile para Android • 1.1.0-beta.10 (168)

**Candidata experimental. Instala ao lado da beta.9.** [Baixar o ZIP com um único APK ARM64](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49274850488/artifacts/16749769568). Extraia o arquivo e abra o APK. Mantenha a instalação atual. O ícone novo é **Nuvio Plus Mobile Teste • Beta 10**. Configure conta, perfil, add-ons, DNS e player no novo pacote. Se o Android oferecer dois apps para abrir um link de login, escolha aquele que iniciou o login.

## Identificação e integridade

[Execução](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49274850488) · [Código compilado](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/f63143359c99eaada641b750dd525451481423f1) · [APK e host](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49274850488/job/151602390371) · [MPV instrumentado](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49274850488/job/151602390195) · [Releitura dos resultados e verificação independente do ZIP](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49287765657/job/151646892811)

| Medida | Resultado |
|---|---|
| Execução em 14/12/2026 UTC | 11:22:51 a 12:35:23, 1 h 12 min 32 s |
| Job Full otimizada | 11:23:10 a 12:35:23, 1 h 12 min 13 s |
| Job instrumentado FullDebug interno | 11:23:11 a 11:40:37, 17 min 26 s |
| APK | 68.284.882 bytes, +12.776 sobre a beta.9. SHA-256 `8b1a16da1239fa8d64fd8d76858cdeeb526298c79a83cce878bd8dde593e7ddd` |
| ZIP | 61.625.073 bytes, +14.873. SHA-256 `de83863cfcb890abccfe32539fc9d49ad7075e90e891bef4b7c0a6c03577ab64`. Retenção de 30 dias, até 13/01/2027 às 12:35:16 UTC |
| Certificado de teste temporário | SHA-256 `12165e7b5dd59c69f5d99e0622fa651a2732d4105709461cfb3e38ad374c5b28`. Não há garantia de atualização futura por cima |
| Identidade | `com.nuvio.plus.performance.beta10`, FullBenchmark, Android 7+ (API 24), arm64-v8a, R8 e Baseline Profile. Atualizador interno desativado, sem permissão de instalar pacotes, sem depuração. Atividade de ensaio desativada e não exportada |
| Instalação | Android 16, API 36 x86_64, tradução arm64-v8a via libndk_translation.so, páginas de 4 KiB. UID novo 10220. UIDs anteriores da edição principal, beta.7, beta.8 e beta.9 em ordem 10216, 10217, 10218 e 10219. Abertura, marcador privado sintético e preferência de DNS intactos em todas as referências |
| Verificação | apksigner, zipalign, manifesto e autoridade FileProvider, integridade ZIP e inventário com e sem referências. As 23 bibliotecas ELF64 AArch64 conferem com os hashes enviados. ZIP e segmentos ELF compatíveis com alinhamento de 16 KiB por inspeção. Falta executar num sistema de 16 KiB |

A [beta.9 original](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49201105745/artifacts/16714738523) conferiu com os hashes do [relatório anterior](beta9-arm64.md). Os certificados e pacotes são diferentes. Os valores de perfil e progresso no marcador são sintéticos. Não houve atualização em cima, cópia de dados nem teste de migração da conta. O Actions comparou o APK instalado, o compilado e o extraído. O armazenamento do GitHub recusou o download direto do ambiente com HTTP 403. O job de auditoria baixou o ZIP original no Actions, conferiu o hash do arquivo, seu único nome interno e o hash extraído. A revisão posterior `b6a1e342` acrescenta essa auditoria, sem alterações no app.

## Recuperação de vídeo

Abra **Configurações → Reprodução → Player → Trocar de motor automaticamente em erro de reprodução**. Para a troca manual, toque no vídeo e nas duas setas horizontais, identificadas como **Alternar mecanismo do player**. Também há a ação **Mudar para libmpv** ou **Mudar para ExoPlayer** no erro de formato, quando compatível. O teste de clique na tela de erro usou um arquivo NUT, a seleção fixa de ExoPlayer, a troca automática desativada e a presença dos botões de nova tentativa e fonte. Um segundo ensaio na mesma tela confirmou a troca automática habilitada. O modo Automático com NUT também avançou. Não houve ensaio humano com TalkBack.

O teste isolado continuou falhando nas duas versões, localmente em 247.000 ms e em HTTP em 0 ms. Na beta.10 o Media3 retornou **4003** e suporte **3**. Na biblioteca Media3 1.8.0 empacotada, 4001 é inicialização, 4003 é falha na decodificação, 4004 é capacidade excedida e 4005 é formato sem suporte. O indicador de capacidade é um campo separado. A falha foi natural, sem injeção. A tela de produção com ExoPlayer fixo recuperou a mesma mídia no libmpv com decodificação por software nesta sessão. Não houve troca para AVC.

[Medições ARM64 e hashes das mídias](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49274850488/artifacts/16751800032). MKV próprio de 555,236 s, 1920 × 1080 a 24 fps, Main 10 nível 5, AAC estéreo 48 kHz e SRT. SHA-256 `4fea222365ca81bbdf71915be7f8dab44ec4103a3dd6489d937b28154463c633`. O identificador registrado foi hvc1.2.4.H150.90. O episódio do celular indicava L150.90 e outra duração.

| Rota na tela | Retomada → fim observado (ms) | Troca → primeiro avanço conjunto observado (ms) | Amostras MPV / maior intervalo | Descartes finais |
|---|---:|---:|---:|---:|
| Arquivo | 247022 → 547531 | 6703 | 74 / 4214 ms | 2828 |
| HTTP com Range | 247022 → 547572 | 9935 | 76 / 4214 ms | 2936 |
| HTTPS em 10.0.2.2, redirecionamento 307 relativo | 247064 → 547406 | 10979 | 75 / 4251 ms | 2840 |
| Nuvio Engine, torrent privado | 247022 → 549946 | 9280 | 77 / 4191 ms | 2691 |

A métrica de avanço compara duas amostras, usando PTS de áudio e número de quadro estimado pelo MPV. Ela inclui a janela de amostragem. Não mede o instante exato da primeira saída, nem quantos quadros chegaram ao painel. Os tempos de erro do Media3 são relativos à sua própria tentativa. A origem temporal da intervenção é a tela. Não se subtraíram relógios diferentes. Não houve intervalo medido sem avanço após a retomada. Houve muitos descartes. A fluidez, o som audível e o sincronismo no Moto G34 permanecem em aberto.

O teste P2P usou o Nuvio Engine nativo no Android, metadados locais de um torrent privado com dois arquivos e uma única fonte HTTP de peças controlada. Perfil equilibrado, armazenamento em memória, atraso nas primeiras requisições. O arquivo de índice 1 e a mesma rota foram observados ao longo da troca, com 92.453.220 bytes verificados e 80.342.595 bytes entregues no fim. Isso não comprova troca com pares públicos, descoberta por magnet, cancelamento sob perda de peças nem o serviço de um add-on. O servidor HTTPS é o computador anfitrião do emulador com certificado de teste no sistema descartável.

Os controles AVC, HEVC Main 8 e AVC com E-AC-3 passaram em arquivo e HTTP, com avanço superior a 60 s, vídeo e áudio. A variante Main 10 com E-AC-3 foi gerada e identificada separadamente, sem reprodução comprovada. Faltam passagem natural por 04:07 desde o início, busca manual integrada, retomada do banco de dados, injeção de todos os códigos e medição física de saída.

## MPV e legendas

A primeira implementação ainda parou em 41 ms. A [rodada intermediária](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49263932991) adiantou o diagnóstico, mas não resolveu todas as falhas. Antes dela, um argumento vazio do script invalidou três repetições do teste original. A versão entregue anexa faixas explícitas depois do início do MPV, com uma alternativa temporizada. Evita selecionar de novo a mesma faixa e consultar todas as propriedades a cada quadro. O monitor roda fora do relógio da interface. A recuperação limitada também considera retomada, duração desconhecida com buffer e ausência de faixa. Não foi demonstrada uma única causa nativa nem que a mudança de GPU tenha sido necessária em todas as execuções.

- **FullBenchmark ARM64 traduzido**. Com início pausado e imediato, respectivamente, o texto esperado apareceu em 1.791 e 1.833 ms e desapareceu. PTS de áudio em 5.793 e 5.790 ms. A prova de texto corresponde à legenda entregue à camada visual.
- **FullDebug x86_64, API 36, páginas de 4 KiB**. O caso original passou no conjunto inicial e nas três repetições. A primeira legenda apareceu em 2.166, 2.000 e 2.000 ms, com áudio em 2.154, 1.994 e 1.983 ms. O texto saiu da tela. A recriação da superfície e o teste Media3 passaram.
- [Matriz por tentativa](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49274850488/artifacts/16746596560). Na primeira rodada passaram 7/10 células. Falharam início imediato sem legenda, desmarcada e SRT. Na segunda passaram 7/10. Falharam início imediato desmarcado, SRT e ASS. A terceira passou em 10/10. Os últimos registros das falhas precederam a superfície pronta. Com o caso original os totais foram 8/11, 8/11 e 11/11. **Aceitação parcial**. A execução verde indica disponibilidade experimental. A matriz mede avanço de 500 ms, não entrega completa do texto em cada célula.
- Uma [tentativa anterior do mesmo código de app](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49267092525/job/151575537612) teve 8/11, 11/11 e 11/11, com um encerramento no caso desmarcado imediato. A parte de compilação teve indisponibilidade de dependências e a repetição foi substituída após longa espera. A alteração final limitou-se aos servidores de dependências e à configuração do Actions.

## Transporte, limites e matriz de regressão

Na beta.9 a função de troca recusava até HTTPS comum. O novo teste de autorização, áudio separado e URL assinada falhou antes da correção. A rota progressiva usa um adaptador HTTP interno de sessão em loopback com identificadores aleatórios, destinos registrados, Range, requisições GET ou HEAD, limites de conexão e cancelamento. O app abre a conexão com o provedor usando OkHttp e o DNS selecionado. Nenhuma VPN ou servidor intermediário externo foi adicionado. Isso não constitui aprovação das regras de um provedor. Cabeçalhos privados ficam fora das opções globais nativas. A comparação de duas origens com MockWebServer conferiu Range e remoção de credenciais. As regras de bloqueio e pergunta aplicam-se a transições de HTTPS para HTTP. HTTP direto continua possível. **Sempre permitir** passou em instalação nova e os três modos persistiram após reinício.

| Origem ou condição | Alcance e limite |
|---|---|
| Arquivo e content | Arquivos diretos. Para content, o adaptador exige concessão de leitura e descritor. O host simulou concessão e recusa. O APK exercitou FileProvider no Media3. Falta validar provedores de documentos externos no MPV. |
| HTTP progressivo, BestCine e TorBox | A troca após a resolução da URL é possível para recursos compatíveis. Testes de URL assinada, resposta sem extensão, credenciais e áudio separado foram distribuídos entre host, Media3 e adaptador. BestCine, Torrentio, TorBox e Premium reais não foram acessados. Não há prova de todos os cabeçalhos de resposta em toda combinação no leitor nativo. |
| HLS, DASH, live e mídia protegida | Manifestos reconhecidos e o caminho especial de chunks ficam com Media3 para preservar o controle de recursos e permissões. Não há troca genérica de DRM ou de live para o MPV. Playlists inesperadas podem ser recusadas. Use ExoPlayer ou outra fonte. |
| P2P e loopback | Exige vínculo ativo, rota correspondente e índice quando informado. Loopback alheio não habilita troca. Se houver divergência, selecione a fonte novamente. DNS de pares e protocolos nativos continua próprio. |
| Outras rotas | RTSP autenticado com TCP funcionou no Media3 com servidor controlado. Não se oferece troca para protocolos exclusivos do leitor nativo, áudio auxiliar não reconhecido ou durante abertura sem controlador. Player externo usa a própria rede. |
| Troca automática | Uma tentativa por identidade de fonte. Troca manual impede retorno automático. O código prioriza motor em ajustes conflitantes. A exclusão mútua nas duas telas foi revisada em código, sem roteiro completo de toques. Em anime SDR elegível o Automático prefere MPV, preservando prioridade de HDR e Dolby Vision. |
| Legendas e add-ons | A seleção por idioma, faixas tardias, desligamento manual e restauração têm testes de host. Sem amostra específica do SubMaker/ElfHosted, o episódio ausente e a distinção de um aviso entregue como fala continuam pendentes. |

**Android Host Full** passou em 2.856 métodos, zero falhas, erros ou ignorados. Em relação aos 2.849 da beta.9, 2.848 nomes permanecem. O método `remoteAndUnownedLoopbackCannotBypassTransportPolicy` deu lugar a um caso positivo remoto e outro negativo para origem local. Os seis adicionais cobrem permissão de documento, retorno de MPV para Media3, congelamento após retomada, duas verificações de transporte e o padrão HTTP da beta.10. A [primeira candidata](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49261299927) foi bloqueada porque o pacote novo não estava incluído entre os que iniciam em Sempre permitir.

| Item do [plano TCL](tcl-mobile-android-verificacao.md) | Evidência e pendência |
|---|---|
| 03 | Host de posição e gestos, Range e retomada no player. Falta validar busca, pausa e velocidade juntas no celular. |
| 04 | [Ajustes HTTP](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49274850488/artifacts/16751462722), persistência, aceite, cancelamento e revogação no APK. |
| 05 | Media3 com redirecionamentos, origem, referências relativas, segmentos, áudio, chave AES, Range e legenda. Falta matriz equivalente completa no MPV. |
| 05A | MPV e RTSP acima. Sem ensaio autenticado externo. |
| 07 | Janela móvel e pausa em host. 404 transitório com uma tentativa. 410 permanente com uma recarga e término limitado. |
| 08 | Duas recuperações HLS na mesma sessão avançaram 60.327 e 60.391 ms com 1.446 e 1.448 quadros, 2.839 e 2.843 buffers de áudio. DASH avançou 60.247 ms com 1.443 quadros e 2.837 buffers de áudio. |
| 09 | Continuidade e Retry-After em host. Falta medir interrupção total, renovação real, segmentos tardios, erro 1002 com perda de rede física e clipe substituto. |
| 11 | Diagnóstico DNS, cache e alinhamento das notas em host. Os dois endereços de serviço IMDB não estão configurados. |
| A11 | Seleção da fonte e renovação no host. Nenhuma afirmação de cobertura integral de 304, 401/403, 404/410, 429/503 e renovação pelo mesmo provedor real. |
| C12 filtros | As três entradas foram exercitadas com vídeo ativo e uma tentativa de reprodução. |
| C12 diagnóstico | Duas tentativas de live, reinício e limpeza no APK. Limites e eventos tardios testados no host. Faltam cópia, expiração e isolamento por perfil em todas as rotas, rotação e falha antes de o P2P gerar a rota. |

A revisão de DNS manteve a base [TCL C18](https://github.com/maurotrindade77/NuvioTV-Plus-/commit/66be904d2888d582d42b81f40e8882ac7f6b1dd8) e a atribuição ao Native Legacy. Testes de TTL da cadeia, Age descontado uma vez antes do teto (60 − 45 = 15 s), expiração, A/AAAA, descarte por geração e recuperação da primeira rota. Duas consultas sobrepostas aos 0 e 5 ms registraram 3 ms na primeira conclusão aos 8 ms e 60 ms na primeira falha. O cliente do adaptador herda o DNS do app, assim como Media3 e consultas de streams por OkHttp. A reprodução por descritor ou arquivo local não requer DNS. Falta validação em rede móvel real. Referências [RFC 8484 §5.1](https://www.rfc-editor.org/rfc/rfc8484#section-5.1) e [Media3](https://developer.android.com/reference/androidx/media3/common/PlaybackException). Ambas as páginas recusaram a consulta HTTP direta aqui. A conferência dos códigos usou o AAR efetivo.

Comparação com o [Nuvio Mobile oficial](https://github.com/NuvioMedia/NuvioMobile/tree/6ae08514ce0bbc2cef23fd3263691d74188f4b57). Os blobs de lib-common e lib-exoplayer são idênticos. LibASS difere. O oficial usa Engine 0.1.8 e MPV 0.2.2. O fork conserva 0.1.7 e 0.2.1. A [mudança de MPV oficial](https://github.com/NuvioMedia/NuvioMobile/commit/b75ab874) trata carregamento em aparelhos sem Vulkan 1.1. Não foi demonstrado benefício neste travamento. Nenhuma biblioteca foi trocada e as atribuições e licenças anteriores permanecem. Não se portou código da TV.

## Desempenho

Mesmos arquivos, configurações de teste e emulador. Ordem beta.9, candidata, candidata, beta.9. Cada linha reúne 20 observações, zero falhas. O tempo inclui chegar à posição de 2,6 s em HLS. A medição não isola primeiro quadro ou áudio.

| Versão e processo | Mediana (ms) | p95 (ms) | Máximo (ms) |
|---|---:|---:|---:|
| beta.9 reiniciado | 3538 | 3554 | 3566 |
| beta.10 reiniciado | 3536,5 | 3544 | 3807 |
| beta.9 aquecido | 3523 | 3552 | 3553 |
| beta.10 aquecido | 3524 | 3550 | 3559 |

Sem evidência de ganho geral de velocidade. Medianas de PSS, Java e memória nativa da beta.10 em KiB no dumpsys foram 115397, 30990 e 23002 após reinício, 108272,5, 19140 e 22606 com processo aquecido. CPU retornou zero nas amostras da candidata e é inconclusiva. Sem comparação de energia, temperatura, catálogo concorrente, simulação integral dos buffers de controle ou retomada a 5 s.

## Roteiro físico pendente

No Moto G34 5G, confirme a versão e o arquivo HEVC de 23:54, teste desde o início e em 04:07 por mais cinco minutos com pausa, rotação, som e legendas. Compare separadamente o AVC de 23:20. Observe SporTV por 20 minutos e o canal com falha tardia por 75 a 90 minutos. Em caso de erro, antes de abrir outra fonte, entre em **Configurações → Rede → Copiar detalhes**. Registre motor, erro e posição. Não envie credenciais nem URLs assinadas.
