# Build Wand

Mod para Minecraft Java Edition 1.19.2 com Forge 43.5.0. Use Java 17. Instale o JAR na pasta `mods` do cliente e também na do servidor em partidas multiplayer.

## Uso

- Segure a varinha na mão principal e pressione **1** para abrir as opções, inclusive durante uma operação. O atalho pode ser alterado em Controles.
- Escolha a operação, o modo e, quando disponíveis, os planos, o preenchimento ou o comprimento da linha.
- Clique com o botão direito para usar a varinha. Preencher, Círculo, Esfera, Quadrado e Cubo usam dois cliques. Agache e clique com o botão direito para limpar o primeiro ponto da próxima seleção.
- Um bloco colocável na mão secundária tem prioridade. Guarde picaretas, machados ou pás nos nove slots da varinha para destruir ou substituir no Sobrevivência.
- O botão de recuperação usa pontos de XP, à razão de 10 pontos de durabilidade por ponto de experiência.
- Use **Cancelar** no menu para interromper uma operação em andamento. A parte executada continua disponível para **Desfazer**.
- Escolher outro item, abrir menus ou editar as próximas configurações permite que a operação atual continue. Mantenha a varinha original no inventário do jogador ou no cursor de um menu. No modo individual, quando ESC pausa o mundo, a fila continua ao retomar o jogo.
- Para continuar uma construção interrompida, selecione a mesma região e solicite **Colocar** novamente. Blocos existentes são preservados. Passe o mouse sobre o progresso no menu para ver a análise da seleção.
- A interface mostra somente a barra de acesso rápido e os slots da varinha. Os materiais das três fileiras do inventário continuam disponíveis durante a construção.

## Desenvolvimento

```bash
./gradlew releaseBuild
./gradlew runGameTestServer
./gradlew runClient
```

O JAR é gerado em `build/libs/buildwand-1.0.2.jar`. Os sete PNGs aprovados ficam em `src/main/resources/assets/buildwand/textures/item`. `releaseBuild` verifica as dimensões e o canal alfa antes de empacotar.

## Limites da compilação atual

- O total mostrado durante a operação é uma estimativa de quantas posições ainda podem ser processadas, considerando a seleção e os limites iniciais. Posições em chunks descarregados são ignoradas para evitar forçar o carregamento do mundo.
- A pré-visualização é uma estimativa calculada no cliente. Ela mostra uma amostra das próximas posições em seleções grandes. O servidor verifica os chunks carregados, as permissões, os materiais, as ferramentas e a validade das posições no momento da execução.
- As operações pulam blocos com entidades de bloco, como baús, e algumas estruturas de múltiplas posições, como camas e portas.
- O histórico de desfazer fica na memória do servidor durante a sessão. Desfazer exige os recursos e o XP recuperados na operação e pode pular posições alteradas, descarregadas ou protegidas. O histórico é limitado para evitar acumular operações grandes.
