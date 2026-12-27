# Nuvio Plus Mobile 1.1.0-beta.19 · ARM64

Base [beta.18, 26187872](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/26187872ecb4593e130ea5cf98d0745c961deec7). O APK de teste tem código 177 e identificador `com.nuvio.plus.performance.beta19`. A instalação mantém a beta.18 e usa dados separados. O pacote pessoal mantém o padrão de permitir mídia HTTP sem criptografia. É possível perguntar ou bloquear em **Configurações → Reprodução**.

## O que mudou

- O Início prioriza as quatro primeiras fileiras habilitadas e as fontes do destaque. Publica resultados individuais na ordem definida pelo perfil. Busca as demais fileiras conforme entram na lista. Se o primeiro grupo não trouxer conteúdo visível, procura nas fileiras seguintes.
- Uma alteração no conjunto de addons preserva as consultas ainda válidas. No retorno ao Início, fileiras carregadas há pelo menos 15 minutos podem ser revalidadas. Uma falha mantém os dados anteriores e permite nova tentativa a partir de um minuto, mediante novo evento. Uma atualização explícita pode antecipar a consulta. As pausas de rede do servidor continuam valendo.
- A seleção de catálogos adapta as [regras do Mobile oficial](https://github.com/NuvioMedia/NuvioMobile/commit/2c05b9471cf877784f16ff97db00eaedcc673842) para pesquisa, visibilidade no Início e gênero obrigatório com valor padrão. A estratégia de carregamento toma como referência o [Início da TV C40](https://github.com/maurotrindade77/NuvioTV-Plus-/blob/8c9ca56ca8c857c5ce30a31139caa4a464d31c5c/app/src/main/java/com/nuvio/tv/ui/screens/home/HomeViewModelCatalogPipeline.kt).
- Se o progresso já está em atualização quando chega um pedido da biblioteca, o coordenador guarda somente a parte pendente. A troca de conta ou perfil cancela o trabalho anterior.
- **Configurações → Rede → Dados e diagnósticos → Logs de sincronização** exibe até 20 medições em memória. A primeira fileira pode estar em cache. Cada medição do Início representa uma rodada de carregamento, incluindo as solicitadas por rolagem. As leituras são chamadas de catálogo no aplicativo. Um acerto de cache HTTP pode evitar tráfego. Os registros não incluem identificadores, endereços, nomes de conteúdos ou tokens.

## Como comparar

1. Use o mesmo perfil, rede, ordem de catálogos e fontes de destaque nas duas instalações. Diferencie a primeira entrada após login de um retorno com cache.
2. Observe o tempo até aparecer a primeira fileira. Role até o fim, volte ao topo e confirme a ordem. Verifique séries, gêneros e **Ver todos**. Volte ao Início antes e depois de 15 minutos.
3. Em outro aparelho, altere o progresso de um episódio e adicione um filme à biblioteca. Volte ao Início no Mobile e confira ambos. Repita após trocar de perfil. Verifique que os dados continuam isolados.
4. Teste o mesmo HEVC Main 10 e a mesma transmissão ao vivo nas duas versões. Os controles de reprodução da beta.18 fazem parte do ensaio prolongado.

## Ensaios do GitHub Actions

O artefato `home-comparison` reúne três rodadas para cada cenário, comparando o código de carregamento do Início extraído da beta.18 com a implementação nova. Ambos usam os modelos e o transporte do mesmo processo de testes. O controle de reprodução usa o APK assinado da beta.18. O código anterior do Início só é compilado nos testes.

Os servidores locais respondem em 60 ms, exceto a quarta resposta do cenário lento, que leva 1.300 ms. Medimos a primeira fileira disponível, o carregamento inicial e a conclusão de todas as fileiras após solicitar as demais. Os testes não medem a renderização de imagens, o tempo de login nem o comportamento de um addon real. A contagem de leituras e os controles de ordem e cancelamento complementam as medições de tempo.
