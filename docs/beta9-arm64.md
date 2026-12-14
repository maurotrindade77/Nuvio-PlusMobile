# Nuvio Plus Mobile para Android 1.1.0-beta.9 (167)

## Objetivo e controles

A [beta.8](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/9ef85637a65358539aa1e28b4b36658130187f3d) tinha duas condições divergentes. A tela bloqueava a recuperação com motor fixo e a decisão de formato abria uma exceção em Automático com a troca desligada. Reproduzi a segunda em `disabledAlsoAppliesToAutoFormatFailures` antes da correção. O teste falhou com AssertionError e passou depois.

A saída de teste é FullBenchmark ARM64 com R8, Baseline Profile e atividade de ensaio privada, desativada. O fluxo normal usa o [inventário da beta.8](../.github/scripts/arm64-native-beta8.json) e confere os [controles assinados](../.github/scripts/verify-optimized-arm64.py) quando disponíveis. O teste de instalação verifica UIDs, abertura, arquivo privado sintético e preferência real de DNS. Os campos de progresso, perfil e add-on no marcador são sintéticos. Esse marcador sozinho não demonstra migração de banco de dados.

## Mudanças e limites

- [Troca de motor](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/11da0a80). O motor em execução decide o destino. Para falha de formato ou decodificação, a tela conserva a mídia e oferece troca segura em arquivo local ou rota interna que corresponda ao estado ativo, arquivo e sessão do motor P2P. Uma troca automática por fonte. Troca manual desarma a automática. Se as duas opções antigas estiverem ativas, a de motor tem prioridade e impede avanço automático para outra fonte. HTTP remoto, debrid, content, RTSP e origens com cabeçalhos não ganham acesso automático ao outro leitor. O rótulo do catálogo não comprova a origem. Em Automático, HDR/Dolby Vision prevalece sobre anime nas rotas locais. A retomada usa busca recente, posição da barra ou posição confirmada. As funções de troca usam a seleção de faixas existente.
- [Legendas](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/b5c30e89). Adaptação de [NuvioMedia/NuvioMobile 2688577](https://github.com/NuvioMedia/NuvioMobile/commit/2688577ef4e4671b5e1a26a64b6a0ac6f8f128ce). Reavaliação de legendas tardias, sem sobrepor desligamento explícito. Sem a resposta do SubMaker não se comprovou se o aviso era uma fala entregue pelo provedor. Nenhum filtro por palavras foi introduzido.
- [DNS](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/0a5d5953). Atribuições ao Nuvio Native Legacy e à [TCL C18](https://github.com/maurotrindade77/NuvioTV-Plus-/commit/66be904d2888d582d42b81f40e8882ac7f6b1dd8). TTL mínimo da cadeia menos Age antes do teto, conforme [RFC 8484 §5.1](https://www.rfc-editor.org/rfc/rfc8484#section-5.1). A primeira rota disponível antecipa o fim da falha em cache somente se ambas as famílias pularam todas as rotas. Limites mantidos em 24 ativos, 24 em espera, 750 ms de fila, 8 s totais e 300 ms de tolerância. O teste 0/5/8 mede 3 ms, com término aos 8 ms. Libmpv, P2P e outros transportes nativos não fornecem prova automática de uso do DoH.
- [Diagnóstico](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/25781f6d). Histórico por perfil em armazenamento privado, até 3 tentativas e 40 eventos por tentativa, validade de 15 minutos após fechamento. Há limpeza e cópia em Rede. Eventos observados pelos clientes instrumentados, identificador local, dados de codec disponíveis e contadores P2P. A ausência de evento não prova falha. Os contadores de áudio e vídeo não medem sincronismo acústico.
- [Primeira execução](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49198598002). O [job FullDebug](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49198598002/job/151350480445) permite continuação. Media3 e recriação da superfície passaram. A legenda SRT no MPV congelou em 41 ms. A matriz de relógio passou em 7/10 combinações. Falharam SRT pausada e imediata em GPU Next sem aceleração e SRT pausada com aceleração. A mesma condição pausada com GPU passou. O relógio nativo também travou com arquivo carregado e superfície pronta. [Recuperação experimental](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/de27df92) tenta uma vez a saída GPU na mesma instância após 3 s de relógio parado antes de 500 ms, com vídeo e legenda selecionada. A preferência salva permanece igual. [Teste da tela](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/69b28f09) usa um NUT incompatível com Media3. Ele não reproduz o erro HEVC 4003.

## Evidências independentes do telefone

Suíte Full Android Host. A primeira rodada passou em 2.847 casos. Com os dois controles do relógio MPV passaram 2.849, sem falhas ou ignorados. Comparei nomes de classe e método com os 2.833 anteriores. Nenhuma remoção. Foram acrescentados quatro testes DNS, quatro de legendas, cinco de motor, um de diagnóstico e dois do relógio. Uma tentativa intermediária tinha uma anotação Volatile duplicada, corrigida antes do envio. O compilador incremental local também recorreu à recompilação completa.

A [geração](../.github/scripts/prepare-codec-fixtures.sh) usa MKV 1920 × 1080 a 24 fps, ciclos de 4 s, marcadores, faixas estéreo a 48 kHz e SRT. Conferi os perfis com ffprobe. No Linux, o FFmpeg decodificou a partir de 247 s. Três leituras HTTP 206 de 16 KiB por mídia coincidiram com o arquivo. O primeiro descarte de quadros em saída nula indicou timestamps duplicados ao arredondar para 24 fps. A repetição com base de tempo de 1 ms concluiu sem esses avisos.

| Mídia | Duração | Local, quadros em 60 s | HTTP, quadros e tempo | Peças em transferência isolada |
|---|---|---|---|---|
| HEVC Main 10 nível 5.0 AAC | 555,236 s | 1441 | 7202 em 300 s | 403 |
| HEVC Main nível 5.0 AAC | 555,236 s | 1441 | 1441 em 60 s | 404 |
| AVC AAC | 555,028 s | 1441 | 1441 em 60 s | 1799 |
| AVC E-AC-3 | 555,028 s | 1440 | 1440 em 60 s | 1845 |

Dois clientes libtorrent 2.1.3 restritos ao loopback, sem DHT, descoberta local nem rastreadores. Uma transferência por vez, limitação inicial, pausa e retomada. Uma comparação de AVC feita logo após o estado de semeadura falhou. Após solicitar descarga do cache e aguardar a gravação, os quatro SHA-256 conferiram. Ensaio separado do Nuvio Engine e de serviços externos.

## Dependências e lacunas

Comparei a [referência oficial 6ae08514](https://github.com/NuvioMedia/NuvioMobile/tree/6ae08514ce0bbc2cef23fd3263691d74188f4b57) com o catálogo e os AAR efetivos. Mantive Media3 1.8.0, MPV 0.2.1 e Nuvio Engine 0.1.7. A mudança MPV 0.2.2 em Vulkan antigo não demonstrou solucionar o caso. O Engine 0.1.8, LibASS e extrator tx3g têm binários diferentes e não houve prova de benefício para este MKV/SRT. Não houve comparação de desempenho isolada com esses quatro binários instalados.

Faltam aparelho físico, chamada Premium, tráfego real do add-on, P2P nativo sob atraso de peças, episódio original com código 4003, confirmação do decodificador substituto nele, áudio e legendas reais, temperatura e energia, Wi-Fi versus dados móveis, rodada de retomada com 5 s e execução com páginas de 16 KiB. A comparação HLS usa o marco de 2,6 s de posição com sinais de quadro e áudio, sem simular carga simultânea de catálogo e capas. Reiniciar o processo não esvazia o cache do sistema operacional. Não há conclusão de ganho geral de desempenho.

## Resultado da entrega de 14/12/2026

[Baixar ZIP com um APK](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49201105745/artifacts/16714738523) · [Execução concluída](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49201105745) · [Código compilado](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/71768744d9b2a2b221cf4f4df5adbd52820d7f01) · [Evidências ARM64](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49201105745/job/151358679545) · [MPV FullDebug](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/49201105745/job/151358679147)

**Edição experimental. Instala ao lado.** A chave temporária difere da beta.8. O ícone é **Nuvio Plus Mobile Teste • Beta 9**. Pacote `com.nuvio.plus.performance.preview`, Android 7.0 ou superior, somente arm64-v8a. A conta e a configuração local começam separadas. A assinatura temporária não garante atualização futura por cima. Não é necessário remover as edições existentes.

| Item verificado | Resultado |
|---|---|
| APK | 68.272.106 bytes, acréscimo de 9.060 bytes sobre a beta.8 |
| ZIP | 61.610.200 bytes, expira em 13/01/2027 às 00h37 de Brasília |
| SHA-256 do APK | `475fb28915cd6b55614a45ceae2e5b36560456068d47a665bfaeaa62b9a4da94` |
| Certificado SHA-256 | `d114d7ceb0de6094a160ad0582fd4b2d7b9c4b79d6f8b14d92b7d1dcace1d8c4` |
| SHA-256 do ZIP | `fe8870c86c3f3a901b088561556845f98eda46066efb5c4c3d11da97d225c0a8` |
| Assinatura e empacotamento | apksigner, zipalign, minSdk 24, R8, perfil de base, sem depuração ou permissão de instalação. 23/23 hashes nativos iguais. Nenhum PT_LOAD abaixo de 16 KiB. A validação estática também passou sem APK histórico. |
| Instalação | Android 16 API 36, x86_64 com libndk_translation.so para ARM64, páginas de 4 KiB. UIDs 10216, 10217, 10218 e 10219 para principal, beta.7, beta.8 e candidata. Marcadores e preferências DNS originais preservados. O Actions comparou o SHA instalado com o candidato e baixou o ZIP, conferiu um arquivo e comparou os bytes. |
| Android Host Full | 2.849 testes aprovados localmente e no Actions, 0 falhas, 0 ignorados. |
| Configuração | O job também informou ausência de IMDB_TAPFRAME_API_BASE_URL e IMDB_RATINGS_API_BASE_URL. Avaliações por esses serviços ficam sem confirmação. |

### Reprodução no APK assinado

**Main 10 permanece pendente.** O Media3 isolado encontrou erro aos 247.000 ms no arquivo e aos 0 ms no HTTP. Esse teste exercita o decodificador diretamente e não aciona a tela de troca. Não foi confirmado erro 4003 nessa amostra, nem a recuperação de Main 10 no MPV. A tela de produção com ExoPlayer fixo selecionado nos ajustes fez a transição para MPV e registrou avanço com NUT. O controle Automático com NUT registrou 2.188 ms, largura 320 e áudio selecionado. Ambos exercitam outra mídia. Sem comprovação de cinco minutos de HEVC Main 10 no Android.

| MKV 1080p24 | Retomada local em ms, início → fim | Busca HTTP em ms, início → fim | Descartes local / HTTP |
|---|---|---|---|
| AVC AAC | 247018 → 307322 | 247018 → 307560 | 1 / 0 |
| HEVC Main 8 AAC | 247018 → 307647 | 247018 → 307496 | 0 / 0 |
| AVC E-AC-3 | 247008 → 307620 | 247008 → 307561 | 7 / 0 |

Nos seis cenários aprovados houve aumento dos contadores de quadro e áudio em doze janelas sucessivas de pelo menos cinco segundos. A latência percebida completa não foi medida. Não houve teste de mídia comercial.

- O 404 breve não exigiu recarga. O 410 permanente terminou após uma recarga. Em HLS houve duas recuperações automáticas na mesma sessão, com avanço de 60.294 e 60.357 ms, 1.445 quadros em cada janela e 2.834 e 2.842 buffers de áudio. DASH avançou 60.224 ms, 1.442 quadros e 2.835 buffers de áudio. O controle beta.7 encerrou com 2004 após falhas de manifesto.
- Passaram os três modos HTTP e persistência, consentimento, cancelamento, revogação, cadeia de redirecionamentos, segmentos com Range, AES, áudio, legenda, MIME variável, formatos, RTSP/TCP autenticado, filtros e recuperação e limpeza do histórico após reinício. O ensaio de HTTP é em loopback controlado.
- Comparação alternada de HLS após encerrar o processo, 10 observações confirmadas por versão sem falhas. Mediana, p95 e máximo em ms foram 3515,5 / 3801 / 3801 na beta.8 e 3536 / 3582 / 3582 na beta.9. O marco inclui 2,6 s de reprodução. A série com processo aquecido não ficou disponível nas anotações consultadas. Sem medição conclusiva de CPU, PSS ou memória nativa.

### MPV em FullDebug x86_64

O workflow permite continuar em caso de falha no ensaio separado. A segunda rodada passou em 7 das 10 combinações do relógio. Falharam SRT pausada em GPU Next com aceleração desligada (83 ms), ASS imediata e início imediato com faixas desmarcadas. A condição pausada SRT com GPU e a com aceleração ligada em GPU Next passaram. O teste original de legendas MPV ainda falhou antes do primeiro texto, com 0 ms e sem avanço ao desligar o áudio. A telemetria não confirmou acionamento da nova recuperação. Passaram legendas Media3 e recriação da superfície do MPV. A variação entre rodadas impede atribuir a falha a uma única causa. A primeira execução foi substituída automaticamente pela segunda antes da publicação.

### Roteiro no Moto G34 5G

Confirmar nome, duração, codec e faixa do episódio. No mesmo HEVC Main 10 de 23min54s, abrir do início, retomar e buscar 04:07. Observar mais de cinco minutos, pausa, rotação, faixa de áudio e legenda. Comparar separadamente com o AVC de 23min20s. Testar SporTV por 20 minutos e um canal com histórico de falha tardia por 75 a 90 minutos. Em caso de falha, copiar o diagnóstico em Configurações → Rede antes de mudar o conteúdo.
