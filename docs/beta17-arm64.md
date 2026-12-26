# Nuvio Plus Mobile 1.1.0-beta.17 · Android ARM64

Esta candidata usa a [beta.16 publicada](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/e7567bc4c2e417b049085b5e9cf13fd6a973158d) como referência. O fluxo de teste gera o pacote independente `com.nuvio.plus.performance.beta17`, código 175, com assinatura temporária de teste. As instalações anteriores continuam disponíveis. Dados, perfis e preferências de uma instalação não são herdados por outra.

Assim como na beta.16, a instalação limpa desta edição pessoal permite mídia HTTP por padrão. HTTP transmite dados sem criptografia. Em **Configurações → Reprodução**, você pode escolher perguntar ou bloquear. Uma escolha salva tem prioridade.

## Verificação rápida

1. Abra **Configurações → Rede → Dados e diagnósticos → Logs de reprodução**. Os [logs locais](logs-mobile-e-comparacao-tv.md) guardam até cinco sessões por perfil, sete dias e 256 KiB. O documento vinculado contém a análise antes das demais adaptações desta versão.
2. Em um canal ao vivo, abra **Fontes**, selecione outra opção e observe o ponto de retomada. Quando a cena não puder ser confirmada, o player exibe um aviso. **Voltar à fonte anterior** só surge se a instalação e a oferta HTTPS continuarem elegíveis. O comando usa os dados atuais do painel, sem reutilizar cabeçalhos antigos. A ação é manual e temporária.
3. Se houver salto, travamento ou perda de áudio, toque no marcador de livro em **Mais controles** e, se possível, aguarde mais 30 segundos. No painel de logs, abra **Tentativas**, veja o motivo, posição original, destino, margem e tempos de decisão, primeiro quadro e avanço de áudio e vídeo. Um traço indica dado não observado. Esses tempos partem da seleção. O avanço de contadores não demonstra áudio audível.
4. Repita depois de uma pausa e de uma busca na transmissão. Compare com a beta.16 em condições equivalentes. Confirme a volta MPV → Media3, o fim de episódio, as faixas e o progresso. Os registros de tráfego do player não medem toda a API de addons.
5. Na lista de fontes, inicie a navegação enquanto outros provedores respondem. Confira foco por teclado, leitor de tela, toque, filtros e escolha da linha com dados atualizados. A política de preservação é reiniciada ao trocar a consulta ou o filtro.

## Critérios de continuidade

O comportamento adapta a [C38 da TV](https://github.com/maurotrindade77/NuvioTV-Plus-/commit/205a830a2f65d0028758b182fef3280198244458). A captura do Media3 expira em 12 segundos. A identidade do segmento inteiro tem prioridade. Para um TS HTTPS comum com cortes diferentes, pelo menos três limites de bytes devem ser consistentes em torno da posição. Para segmentos TS reagrupados, o observador calcula resumos locais sobre leituras naturais completas, sem manter o vídeo ou pedir blocos adicionais. A amostra tem de conter a cena e contexto nos dois lados.

O observador limita o histórico a 24 segmentos, com até 2 MiB por parte e até oito partes por grupo. A decisão também exige margem de janela e compatibilidade temporal quando as duas playlists têm data de programa. Conteúdo cifrado, leituras incompletas, descontinuidades e provas ambíguas não autorizam o alinhamento por conteúdo. O player não segura a partida esperando uma comparação nem busca uma posição depois de já mostrar a cena. O par anterior e o atraso da janela permanecem alternativas estimadas. O retorno ao motor MPV não transporta um relógio de playlist do Media3.

## Leitura paralela e carga de rede

Mantida a leitura sequencial do Mobile. O ensaio local reproduz a hipótese de duas conexões em blocos de 16 MiB. O servidor simula 25 ms de espera inicial e 16 MiB/s por conexão, situação favorável ao paralelismo. Executam-se três rodadas por condição e comparam-se medianas.

| Consumo planejado | Conexões | Primeiro MiB | Até concluir ou interromper | Bytes enviados além do consumo |
|---|---:|---:|---:|---:|
| 1 MiB | 1 | 95,3 ms | 95,4 ms | 65.536 |
| 1 MiB | 2 | 93,1 ms | 96,3 ms | 1.245.184 |
| 32 MiB | 1 | 92,3 ms | 2.114,3 ms | 0 |
| 32 MiB | 2 | 92,4 ms | 1.080,3 ms | 0 |

O segundo pedido adiantou a conclusão da transferência longa. Trouxe pouca diferença para o primeiro MiB e aumentou o descarte no abandono. O ensaio usa HTTP de loopback e um consumidor sintético. Não é uma medição do primeiro quadro, da bateria, de um provedor real ou da implementação completa da TV. Para reavaliar, medir também em aparelho físico, com banda compartilhada e rede móvel.

## Verificações reproduzíveis

```bash
python3 -B .github/scripts/assess-progressive-reads.py
python3 -B .github/scripts/test-review-playback.py
./gradlew :composeApp:testAndroidHostTest --max-workers=3 \
  -Pnuvio.android.distribution=full -Pnuvio.ios.distribution=appstore
```

A comparação no Actions valida o [APK de referência da beta.16](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/51991499347/artifacts/17929363365), inclusive seu certificado e SHA-256. A análise funcional é separada da publicação experimental. A presença do APK por si só não comprova aprovação dos ensaios prolongados.
