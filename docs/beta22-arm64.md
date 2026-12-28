# Nuvio Plus Mobile 1.1.0-beta.22 · ARM64

A base é a [beta.21, 0cc255f2](https://github.com/maurotrindade77/Nuvio-PlusMobile/commit/0cc255f2d50f51f45e10230043eee67157b3849e). A versão usa o código 180, o pacote `com.nuvio.plus.performance.beta22` e uma assinatura temporária do GitHub Actions. Extraia o APK do ZIP. A instalação pode coexistir com a beta.21 e mantém dados locais separados.

## Como conferir as seis frentes

1. **Trakt.** Depois da primeira sincronização, altere só uma lista e aguarde a atualização automática. O aplicativo compara os marcadores remotos e baixa os itens alterados. A atualização manual completa continua disponível. As leituras de sincronização e das listas preservam o conteúdo salvo durante a espera de HTTP 420 ou 429. Um prazo maior em `Retry-After` também prevalece sobre o intervalo local. Os testes simulam os limites sem gerar tráfego real.
2. **Simkl e MDBList.** Uma posição derivada só da porcentagem usa a duração da fonte aberta. Com 50% de progresso em um filme de 100 minutos, uma edição de 90 minutos deve começar aos 45 minutos. Uma posição absoluta válida permanece prioritária. No Android, o Media3 aguarda o posicionamento inicial e o MPV recebe a posição na abertura do arquivo.
3. **Próximo episódio.** Com a preferência pelo grupo de maratona ativada, a reprodução automática dá prioridade à mesma instância do addon. Se a fonte não responder a tempo ou for inelegível, o player usa as demais opções disponíveis. A seleção manual, os downloads e a confirmação de reprodução contínua continuam disponíveis.
4. **Legendas.** Com a sincronização automática habilitada, abra a lista de legendas e mantenha pressionada a legenda externa selecionada. O painel mostra o ajuste, a cobertura e a referência usada. A sincronização pelo áudio depende do suporte do player. Um toque longo no botão de legendas do player alterna entre desligar e restaurar a seleção.
5. **Reassistir pelo Simkl.** Contas Simkl PRO ou VIP podem acompanhar novas sessões na tela inicial e marcar episódios reassistidos. Há modos desativado, semiautomático e automático. O Simkl aplica uma janela de 48 horas. O progresso local usa os marcadores de créditos já obtidos quando disponíveis.
6. **Brilho.** Em Reprodução, ative “Lembrar brilho”, ajuste o nível por gesto e reabra o player. A opção vem desligada. O ajuste fica no aplicativo e a saída do player restaura o brilho do sistema.

## Diagnóstico e comparação

O controle de instalação e da tela inicial usa a beta.21. O fluxo verifica testes Android, assinatura, versão, arquitetura e instalação isolada antes de disponibilizar o artefato de teste. Os ensaios prolongados de reprodução são posteriores à publicação.

Em dez recuperações naturais de HEVC Main 10 no emulador, a mediana até o avanço de áudio e vídeo foi de 9,982 s na beta.19 e 12,465 s na beta.20. Medindo apenas a fase após a troca para o MPV, a mediana passou de 7,241 s para 9,625 s. O ensaio da beta.22 separa o tempo até a falha, a troca de motor e o avanço audiovisual no MPV. Exclui a reprodução direta e a troca forçada dessas medianas. As medições do emulador não determinam o desempenho em um celular ARM64.

## Origem das mudanças

Adaptações de 28 de dezembro de 2026 do [Nuvio Mobile](https://github.com/NuvioMedia/NuvioMobile/tree/c6079736356ff3294dc3fb44216215f82eada23d), sob GPL-3.0.

- Sincronização do Trakt por skoruppa, Niklaus1911, Matt, tapframe e Nayif, incluindo `dc8cac12` e `6c3f0896`.
- Sessões do Simkl e créditos por skoruppa, Nayif e ibrahim-iqbal em `fb6966ae` e `2e5edd6e`.
- Retomada por kernexshadow e skoruppa em `c32aa611` e `770e68ca`.
- Seleção de fonte e painel de legendas por skoruppa em `021fd7aa` e `38541a02`.
- Preferência de brilho por tapframe em `e10c7efe`.
