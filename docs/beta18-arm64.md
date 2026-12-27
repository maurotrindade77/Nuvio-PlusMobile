# Nuvio Plus Mobile 1.1.0-beta.18 · ARM64

A referência é a [beta.17 corrigida da execução 128](https://github.com/maurotrindade77/Nuvio-PlusMobile/actions/runs/52018267040/artifacts/17939149065). O pacote de teste com código 176 usa `com.nuvio.plus.performance.beta18` e assinatura de teste. É possível manter a beta.17 instalada. Perfis e preferências ficam separados. A instalação limpa da edição pessoal permite mídia HTTP sem criptografia. A opção de perguntar ou bloquear continua em **Configurações → Reprodução**.

## O que testar no telefone

1. Comece pelo mesmo vídeo de 8 bits e pelo mesmo HEVC Main 10 nas duas versões. Compare o início, uma busca, uma pausa e a retomada. Anote se o aplicativo usa Media3 ou MPV, se a imagem aparece e se o áudio é audível.
2. Durante a reprodução, selecione outra faixa de áudio e uma legenda. Confira a posição e as faixas após uma troca. Uma escolha manual continua desarmando a recuperação automática do incidente.
3. Se observar um problema, toque no marcador em **Mais controles** e espere cerca de 30 segundos se possível. Abra **Configurações → Rede → Dados e diagnósticos → Logs de reprodução → Tentativas**. Compare o componente, o perfil, o nível, o tier e a quantidade de decodificadores compatíveis com a faixa.
4. Um traço representa informação indisponível. O erro Media3 4003 indica falha na decodificação. O campo de suporte 3 indica capacidade excedida e o 4 indica formato atendido. Um aparelho pode declarar suporte e falhar na prática. O modo de hardware é o informado pela plataforma.
5. Teste uma transmissão HLS e o comando **Voltar à fonte anterior** quando disponível. As regras de continuidade, o histórico de até cinco sessões por perfil e as pausas compartilhadas dos addons seguem as da [beta.17](beta17-arm64.md).

## Decisão de recuperação

O player usa os decodificadores consultados pelo Media3 na sessão atual. Nenhum pedido de vídeo, manifesto ou addon é realizado para descobrir essas capacidades. O suporte anunciado, sozinho, não provoca a troca. O player primeiro tenta reproduzir com a seleção normal do Android.

Após uma falha permanente de vídeo HEVC identificada, um decodificador de hardware diferente que suporte a faixa pode ser priorizado uma vez. Se não houver alternativa útil, a reprodução segue para o tratamento de erro existente sem recriar o Media3 apenas para priorizar extensões de áudio e AV1. A transferência para o MPV mantém a preferência de troca automática, as restrições da fonte, a posição pendente e a restauração de faixas. As proteções HTTP continuam valendo. O modo de recuperação do MPV por software é restrito à troca automática. O teste não mede bateria.

Os registros aceitam dados estruturados, um nome de componente de plataforma com formato limitado e códigos numéricos. Não persistem a mensagem da exceção, cabeçalhos, URLs ou o título do vídeo nesse diagnóstico.

## Validação no Actions

- O teste direto exige Media3 em HEVC Main de 8 bits, sem erro nem troca de motor.
- O controle de recuperação injeta um componente HEVC inexistente só na atividade privada de teste. O Media3 precisa falhar, e o MPV precisa retomar na mesma sessão. A atividade permanece desativada e sem exportação no APK.
- As dez rotas Main 10 sem injeção aceitam reprodução direta ou recuperação comprovada. São verificados avanço simultâneo de áudio, vídeo e posição, amostras da imagem, retomada e, no vídeo longo, fim da reprodução. Os dois controles isolados de Main 10 continuam registrando falhas do Media3 mesmo se o player completo recuperar.
- A comparação pareada verifica a assinatura e os hashes do controle, a identidade dos pacotes e 80 aberturas HLS em Android 16 emulado. A publicação do artefato e a aceitação funcional são etapas distintas.

## Dolby Vision e HDR

A [proposta oficial 3177](https://github.com/NuvioMedia/NuvioMobile/pull/3177) estava aberta na revisão `15a3cc04`. Ela altera o ExoPlayer e o extrator, adiciona libdovi e processamento nativo para conversão de metadados. A beta.18 mantém o comportamento existente de HDR e Dolby Vision. O caminho rápido de recuperação não altera faixas sinalizadas como HDR, criptografadas ou em modo túnel. Para avaliar conversão de perfil 7, perfil 8.1 e HDR10+, ainda são necessários controles de cor, brilho e metadados em telas compatíveis, além de consumo e integridade das novas bibliotecas.
