# Nuvio Plus Mobile Android • recuperação do manifesto ao vivo

Base de comparação `aa246af8` (beta.7, 165). A gravação de 12/12 mostrou sete HTTP 404 no tipo 4 do Media3 e o código 2004 após o início da reprodução. O relatório não identifica o protocolo, o provedor ou a causa da indisponibilidade. A duração exibida na captura pode variar com a janela ao vivo.

## Caminho dos dados

O cliente OkHttp de reprodução não usa cache HTTP em disco. O Media3 recebe a URI efetiva da resposta após os redirecionamentos. O leitor HLS usa essa base para caminhos relativos. As fontes adaptativas ficam fora do cache progressivo. A política de HTTP, a validação TLS, a filtragem de cabeçalhos por origem e o DNS selecionado continuam em vigor. O app usa os parâmetros fornecidos pela própria playlist ou pelo redirecionamento, sem propagar a assinatura da entrada para outros destinos.

O rastreador usa o identificador da carga na tentativa atual e associa o erro final à operação, ao intervalo, ao recurso e ao status. A requisição fica apenas na memória do player. O cancelamento imediatamente anterior ao erro final preserva a evidência. A conclusão bem-sucedida descarta a falha daquela carga. O diagnóstico em Configurações → Rede registra eventos, tempos e contadores sem gravar endereços, cookies ou cabeçalhos.

Após primeiro quadro em uma janela dinâmica pronta, o Media3 pode resolver falhas transitórias. Um erro terminal de manifesto 404 ou 410 permite reconstruir a fonte pela entrada original. Um MPD que fica em carregamento com até 500 ms em buffer e quatro falhas recentes da mesma tarefa também pode ser reaberto. O player mantém a intenção de pausa. O orçamento é de uma reabertura e, quando aplicável, uma renovação equivalente pelo add-on do canal em até 40 s a partir da intervenção. A consulta usa no máximo 15 s do saldo e respeita o intervalo existente de 60 s. Fontes de servidor ou com áudio separado sem substituto seguro não são trocadas automaticamente. O orçamento local rearma após 15 s de progresso real. Uma tentativa manual cria uma nova sessão de fonte.

## Verificação

- A suíte `:composeApp:testAndroidHostTest` cobre correlação, erros encapsulados, cancelamento, reinício, progresso, expiração e respostas atrasadas do add-on.
- O Actions instala a edição ARM64 em um emulador Android 16. O roteiro `.github/scripts/verify-live-manifest.py` usa o APK assinado beta.7 quando disponível e o novo APK com a atividade privada habilitada no emulador. Os segmentos continuam válidos. A entrada passa de HTTPS para HTTP e volta para HTTPS. A playlist filha HLS usa caminho relativo e assinatura própria. O MPD dinâmico indica seu endereço de atualização.
- A prova exige crescimento dos contadores de áudio e vídeo por pelo menos 60 s após a recuperação e uma segunda interrupção no HLS. Uma advertência de prova incompleta classifica o APK como experimental. Consulte as anotações da execução correspondente.
- A validação no provedor real exige abrir o canal no celular e comparar os eventos da mesma sessão em Diagnóstico da reprodução ao vivo. Testar também pausa, mudança de canal e troca de rede. Evitar compartilhar links privados.
