# MagicBuildWand

Esta branch é para Minecraft Java Edition 1.21.11 com NeoForge 21.11.48 e Java 21. Instale o JAR na pasta `mods` do cliente e também na do servidor em partidas multiplayer.

Para Minecraft 1.21.11, baixe o JAR identificado por `MC1.21.11-NeoForge21.11.48`. O arquivo `MagicBuildWand-1.0.7.jar` da release `v1.0.7` exige Minecraft 1.19.2 e Forge 43.5.0.

MagicBuildWand usa o ID interno `buildwand` e conserva os registros, ferramentas, configurações e durabilidade das varinhas salvas nas versões anteriores.

## Uso

- Segure a varinha na mão principal e pressione **1** para abrir as opções, inclusive durante uma operação. O atalho pode ser alterado em Controles.
- Escolha a operação, o formato e, quando disponíveis, os planos, o preenchimento, a extensão ou o comprimento da linha.
- **Extensão** vale para Círculo, Esfera, Quadrado e Cubo. **Superior** e **Inferior** dividem a forma pelo centro e compartilham a linha ou plano central. No plano XZ, **Superior** aponta para o norte e **Inferior** para o sul. As formas ocas mantêm somente a casca original da metade escolhida.
- Clique com o botão direito para usar a varinha. Preencher, Círculo, Esfera, Quadrado e Cubo usam dois cliques. O primeiro ponto recebe a cor da varinha e o contorno branco acompanha a mira depois da marcação. Clique no ar para cancelar a seleção pendente.
- Em **Direção**, as setas indicam os oito trajetos externos da grade. O indicador central coloca blocos no lado oposto à face clicada. A linha aceita de 1 a 25 blocos.
- Um bloco colocável na mão secundária fornece o material de **Colocar** e **Substituir**. Em **Destruir**, ele funciona como filtro e fica na mão secundária. Deixe essa mão vazia para destruir todos os tipos elegíveis. Guarde picaretas, machados ou pás nos nove slots da varinha para destruir ou substituir no Sobrevivência.
- O modo **Área** conecta os blocos iguais pelos lados e pelas diagonais no plano da face clicada.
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
./gradlew runServer
```

O JAR é gerado em `build/libs/MagicBuildWand-1.0.11-MC1.21.11-NeoForge21.11.48.jar`. Os sete PNGs de 32 × 32 ficam em `src/main/resources/assets/buildwand/textures/item`. `releaseBuild` verifica os sprites, os metadados do JAR e se o arquivo contém todas as classes compiladas para Java 21.

## Limites da compilação atual

- O total mostrado durante a operação é uma estimativa de quantas posições ainda podem ser processadas, considerando a seleção e os limites iniciais. Posições em chunks descarregados são ignoradas para evitar forçar o carregamento do mundo.
- A prévia constrói a malha por região. O lote atual usa modelos com 75% de opacidade para colocação e faces vermelhas com 50% de opacidade para destruição. As posições elegíveis além do lote atual aparecem com contornos azuis. O servidor confirma materiais, ferramentas, permissões e posições válidas durante a execução.
- Em **Colocar**, a varinha ignora a colisão com mobs durante a colocação. A física normal do Minecraft volta a valer em seguida.
- As operações pulam blocos com entidades de bloco, como baús, e algumas estruturas de múltiplas posições, como camas e portas.
- O histórico de desfazer fica na memória do servidor durante a sessão. Desfazer exige os recursos e o XP recuperados na operação e pode pular posições alteradas, descarregadas ou protegidas. O histórico é limitado para evitar acumular operações grandes.
