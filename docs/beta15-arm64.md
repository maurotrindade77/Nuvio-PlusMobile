# Nuvio Plus Mobile 1.1.0-beta.15 · Android ARM64

A base é o commit [e4c62d57](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/e4c62d573262dedc985cb1aed35eaebd6c6ce644) da beta.14. A referência das adaptações é [ceaf9007](https://github.com/maurotrindade77/NuvioTV-Plus-/tree/ceaf900788c90564e65680aa4271ff47bb003069/docs/optimization/tcl-p755) da TV. O fluxo de teste usa FullBenchmark, código 173 e pacote `com.nuvio.plus.performance.beta15`. A beta.14 pode permanecer instalada. Os dados locais e as preferências de cada instalação ficam separados.

## Instalação e validação

Baixe o artefato `nuvio-mobile-full-optimized-arm64-teste` da execução correspondente ao commit da beta.15 no GitHub Actions. Extraia o único APK do ZIP. A assinatura é de teste. Se o fluxo usar uma chave temporária, outra compilação do mesmo pacote pode exigir reinstalação.

A etapa de instalação verifica a beta.14 publicada no [Actions](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/51893603793/artifacts/17891642222). O fluxo valida ZIP, arquivo, certificado, versão e arquitetura. Depois confere os dados privados e o DNS no emulador e compara o APK instalado com o arquivo baixado do novo artefato. A aceitação técnica dos ensaios prolongados continua separada. Consulte o resultado de `technical-acceptance` e o arquivo `acceptance.json` em `arm64-measurements`. A comparação de abertura usa a beta.14 assinada como controle e a beta.15 como candidata, com identificação das 80 amostras.

## Roteiro de regressão

1. **Tráfego.** Usar servidores locais. Gerar 429 e 503 com prazo em catálogo, fontes e eventos declarados. Durante a pausa, conferir que a mesma origem não recebe envios e que outra porta permanece disponível. Pedidos de eventos passam pela fila na ordem de cada instalação. Ações recusadas durante a pausa não são repetidas automaticamente. Os limites são locais e não representam a cota de nenhum provedor.
2. **Troca de transmissão.** Testar ao vivo, após pausa e depois de voltar na linha do tempo. Na ausência de correspondência exata, conferir a prioridade do atraso manual. A regra automática exige margem, referências consistentes e janela sem cortes. Testar 404 de segmento e playlist separadamente. Não há segunda reprodução para comparar fontes.
3. **Vídeos e episódios.** Conferir retomada de arquivo progressivo remoto sem cache, mudança de ETag forte, legendas e faixas. Conferir o cartão com créditos fora da duração, cenas pós-créditos e o botão Fontes durante a contagem e no final. A seleção manual deve preservar o vídeo atual. Um erro transitório do IntroDB permite nova consulta em outra abertura.
4. **Abertura.** Para vídeo remoto elegível no Media3, simular carga sem avanço e estado pronto sem saída. Conferir a reabertura única na mesma fonte, a retomada da posição e a preservação de pausa. Uma troca automática por tempo esgotado depende das preferências e da seleção automática. Verificar separadamente MPV, fontes locais, transmissão ao vivo e reprodução em grupo.
5. **Perfis e navegação.** Rolar durante uma busca, aguardar novas fontes e selecionar a mesma linha. Repetir no player e mudar de filtro. Limpar diagnósticos com dois perfis e conferir que consumo, ajustes, progresso e o outro perfil permanecem intactos. No Android com Nuvio Sync, voltar à tela inicial e conferir o progresso de outro dispositivo. A consulta curta é restrita ao progresso e aos itens assistidos, com intervalo de pelo menos 10 s e verificação periódica em primeiro plano.

## Reprodução local das verificações

```bash
python3 -B .github/scripts/test-review-playback.py
./gradlew :composeApp:testAndroidHostTest --max-workers=3 \
  -Pnuvio.android.distribution=full -Pnuvio.ios.distribution=appstore
```

Os testes sintéticos não comprovam a qualidade no aparelho físico ou a compatibilidade com uma conta de um serviço externo. O APK é experimental e não é uma assinatura de produção.
