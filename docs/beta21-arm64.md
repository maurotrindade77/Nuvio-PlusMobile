# Nuvio Plus Mobile 1.1.0-beta.21 · ARM64

A base é a [beta.20, bb17c728](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/bb17c7286cc7d0804f1c33d23df55442cb0b74b9). A versão de teste usa o código 179, o pacote `com.nuvio.plus.performance.beta21` e assinatura temporária do GitHub Actions. Extraia o APK do ZIP. A instalação é independente da beta.20, com armazenamento local separado. A preferência de mídia HTTP continua disponível em Reprodução.

## O que mudou e como conferir

1. **TV ao vivo.** A busca de fontes reutiliza o cache de até 30 segundos. Para consultas novas, o aplicativo reserva um intervalo mínimo de 800 ms entre canais diferentes e admite até 18 canais distintos em uma janela móvel de 60 segundos por perfil e origem. Quando uma troca é adiada, a tela informa a espera. Uma tentativa recusada não renova a pausa. Esses limites do cliente complementam as proteções de 429 e 503. A leitura de segmentos e a recuperação do player continuam independentes. Use o teste local para simular o limite, sem gerar carga em provedores reais.
2. **Addons.** As mudanças na lista de uma conta autenticada ficam pendentes por perfil, conta e servidor. O cliente verifica a lista remota antes de enviar as mudanças. Para conferir, desative um addon já instalado com a rede indisponível, altere outro no painel e reabra o aplicativo após reconectar. A sincronização deve conservar as duas edições. Uma instalação nova ainda precisa obter o manifesto.
3. **Perfis.** As configurações do Debrid são recarregadas na mudança de perfil. A biblioteca na nuvem descarta respostas antigas. Ao encerrar a sessão, os dados temporários da conta são limpos. Confira a troca de perfil durante uma atualização da biblioteca.
4. **Legendas ASS.** Com Media3 e libass no modo de efeito de vídeo, escolha uma segunda faixa de áudio e ative a legenda. Confira áudio, posição e legenda quando o player for recriado.
5. **Ainda assistindo?** Nas opções de reprodução do próximo episódio, habilite a reprodução automática e a confirmação. A opção começa desligada. Escolha de dois a seis avanços automáticos consecutivos, com três como valor inicial. Quando chega o momento da pergunta, o aplicativo evita a busca antecipada e pausa por até 60 segundos. É possível continuar ou sair. A confirmação não se aplica à TV ao vivo nem às sessões em grupo.
6. **Filtros de fontes.** Na tela de fontes e no painel do player, combine áudio, legenda, resolução, formato e faixa de tamanho. A seleção fica salva no aparelho por título e perfil e pode ser removida por **Limpar**. O formato e o tamanho dependem dos metadados disponíveis. Os filtros atuam sobre resultados locais e preservam as regras de seleção automática.

## Origem das adaptações

O código e os testes incorporam mudanças do [Nuvio Mobile](https://github.com/NuvioMedia/NuvioMobile/tree/c6079736356ff3294dc3fb44216215f82eada23d), sob GPL-3.0, adaptadas ao Plus em 28 de dezembro de 2026.

- tapframe — edições pendentes de addons (`bb409992`) e limpeza da nuvem (`fd31661e`).
- Dominic Anaeto e Dominic — troca de perfil e saída (`cc172652`, `3d657595`, `75be990c`, `2856c787`) e faixa de áudio ao recriar o player (`be275966`).
- kvnshroom — confirmação de reprodução contínua (`95f2819c`, `0a46153b`, `4cb80c5c`, `43e143a3`).

O [cliente BestCine v1.1.39](https://github.com/BestCine/BestCine/tree/d541f26f48c128b7b083d3adc316e160eefb15d0) serviu de referência para a prevenção de trocas excessivas e a persistência dos filtros. Esses parâmetros são referências de comportamento do cliente. As regras do serviço podem variar.
