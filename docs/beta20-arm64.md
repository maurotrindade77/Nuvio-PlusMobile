# Nuvio Plus Mobile 1.1.0-beta.20 · ARM64

Base [beta.19, 5085f4c2](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/5085f4c23811a8ddd0cdbe124262b94f26c99d20). O pacote de testes `com.nuvio.plus.performance.beta20`, código 178, usa assinatura temporária e armazenamento separado. Pode ser instalado ao lado da beta.19. A instalação limpa mantém a permissão de mídia HTTP sem criptografia da versão anterior. É possível escolher perguntar ou bloquear em **Configurações → Reprodução**.

## Início e rede

- O Início mantém a ordem do perfil e as quatro primeiras fileiras habilitadas mais os destaques. Se a janela de um servidor estiver cheia, as fileiras já solicitadas de outros servidores podem ocupar as vagas. A próxima oportunidade de envio é calculada a partir dos pedidos reais. O adiamento no Início dura no máximo um segundo por leitura e pode ser interrompido pela troca de perfil.
- As fileiras visíveis ganham prioridade na revalidação. A rolagem continua solicitando fileiras ainda não carregadas. Mudar o foco de uma fileira para outra não força a recarga do conteúdo.
- O limitador HTTP continua decidindo sobre cada envio. Mantém o máximo de quatro inícios por segundo e três trocas simultâneas até a chegada dos cabeçalhos por origem. As pausas de 429 e 503, os prazos do servidor e a prioridade das fontes de reprodução continuam em vigor.
- **Configurações → Rede → Dados e diagnósticos → Logs de sincronização** mostra os picos de espera na fila do Início e no limitador de rede para até 20 servidores recentes. Os números são temporários. Não são endereços, identificadores de addons ou medidas de latência do servidor. Os picos podem vir de leituras diferentes. Os dados ficam na memória e são apagados na troca de perfil.

## Sincronização no Android

Ao sair do player interno ou voltar ao Início pela navegação, um perfil autenticado e online pode solicitar a biblioteca após 2,5 segundos. Uma leitura recente da biblioteca evita nova consulta por dois minutos. O acompanhamento do progresso no Início continua separado.

Ao voltar ao primeiro plano, o aplicativo pode buscar configurações do perfil, lista de addons e preferências do Início no painel web. A consulta aguarda 2,5 segundos e respeita uma janela de 15 minutos. Uma sincronização completa bem-sucedida também cobre esse intervalo. Consultas simultâneas do perfil são agrupadas. Um erro de rede não inicia um ciclo de tentativas. A revalidação das fileiras antigas continua independente do painel.

## Como validar no celular

1. Compare as duas instalações com o mesmo perfil, rede, ordem de catálogos e destaques. Role até entrar no segundo addon e confira a ordem das fileiras.
2. Após dois minutos sem atualizar a biblioteca, salve um filme em outro dispositivo. Saia do player e confira a biblioteca. Verifique o progresso separadamente com o Nuvio Sync.
3. Altere no painel web a ordem dos catálogos ou a ativação de um addon. Após a janela de 15 minutos, traga o aplicativo ao primeiro plano. Confirme a mudança e consulte os logs. Troque o perfil e confira se os dados da sessão anterior desapareceram.
4. Compare o mesmo vídeo HEVC Main 10 e uma transmissão ao vivo nas duas versões.

O artefato `home-comparison` contrapõe o código do Início da beta.19 ao da beta.20 no mesmo transporte local. São três rodadas por versão e cenário. O cenário `busy` usa oito catálogos de A seguidos de quatro de B. A coluna `other_origin_ms` mede a primeira fileira de B e vale −1 nos demais cenários. As medições abrangem a disponibilidade dos dados, sem renderização, imagens, login ou servidores reais. A comparação de reprodução utiliza o APK assinado original da beta.19.
