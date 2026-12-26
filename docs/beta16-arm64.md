# Nuvio Plus Mobile 1.1.0-beta.16 · ARM64

Esta edição experimental parte de [5d007ceb](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/5d007ceb33c510a72ec0641c2c7ee706d7bb8205). O GitHub Actions gera o FullBenchmark de código 174, pacote `com.nuvio.plus.performance.beta16`, como artefato `nuvio-mobile-full-optimized-arm64-teste`. Extraia o APK do ZIP. A chave é de teste e pode mudar em outra compilação. O pacote da beta.15 pode permanecer instalado e conserva seu próprio armazenamento.

O fluxo compara a candidata com a [beta.15 assinada](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/51971129263/artifacts/17922068507). Confere o ZIP, a assinatura, a arquitetura, a versão, o isolamento dos dados e os bytes do arquivo instalado. A publicação experimental antecede o resultado da etapa independente `technical-acceptance`. O resultado dos testes prolongados fica em `arm64-measurements/acceptance.json`.

## Casos de regressão

1. **Transmissão ao vivo.** Abrir HLS ao vivo pelo canal e por URL sem identificação de canal. Alternar Media3 → MPV → Media3. Confirmar áudio, imagem e avanço nas três etapas. Uma transmissão identificada pelo Media3 reabre na posição padrão ao mudar de motor. A posição antiga na janela móvel pode já ter expirado. Testar separadamente vídeos sob demanda com retomada, troca de fonte com atraso manual e troca de episódio.
2. **Final do vídeo.** A posição e o contador de áudio no MPV usam uma leitura de tempo de áudio por amostra. O ensaio captura o primeiro registro ao alcançar 1.433 s sem aguardar outro ciclo de 3,5 s. Continua exigindo avanço real, ausência de paradas e confirmação do fim pelo MPV. Uma leitura ausente continua inválida. No celular, verificar os segundos finais por ouvido e com legendas.
3. **Addons.** Respostas 503 sem prazo válido suspendem novas chamadas da origem por cinco segundos. Um prazo válido do servidor prevalece. O padrão para 429 sem prazo continua em um segundo. Eventos, consultas e buscas de fontes compartilham a pausa. A mídia e outras origens têm tráfego separado. Eventos recusados não são repetidos automaticamente.
4. **Tempos do MPV.** A leitura de `mpv-clock-measurements` calcula os intervalos dentro de cada tentativa. `bound-load` mede da conexão da superfície ao comando de carga. `queue` mede a espera a partir do momento em que tanto a superfície quanto o pedido estavam disponíveis. `setup` mede a preparação até o comando e `load-loaded` mede até a confirmação de carregamento. Comparar mediana, p95 e quantidade de pares válidos. Tentativas sem uma etapa ou com etapa ambígua não entram no intervalo correspondente.
5. **Progresso.** Com servidor local em pausa, salvar progresso, aguardar a expiração e executar uma nova ação. Conferir que a nova ação chega uma vez, que eventos antigos continuam ausentes e que o progresso se mantém após recarregar o repositório local. Conferir também no celular o estado de assistido do perfil em uso.

## Verificações locais

```bash
python3 -B .github/scripts/test-review-playback.py
./gradlew :composeApp:testAndroidHostTest --max-workers=3 \
  -Pnuvio.android.distribution=full -Pnuvio.ios.distribution=appstore
```

Os ensaios usam mídia de teste e servidores controlados. Cotas e compatibilidade de provedores externos, qualidade de áudio audível e desempenho em dispositivo físico precisam de confirmação separada.
