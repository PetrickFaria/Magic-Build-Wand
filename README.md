# Build Wand

Mod para Minecraft Java Edition 1.19.2 com Forge 43.5.0. Use Java 17. Instale o JAR na pasta `mods` do cliente e também na do servidor em partidas multiplayer.

## Uso

- Segure a varinha na mão principal e pressione **1** para abrir as opções. O atalho pode ser alterado em Controles.
- Escolha a operação, o modo e, quando disponíveis, os planos, o preenchimento ou o comprimento da linha.
- Clique com o botão direito para usar a varinha. Preencher, Círculo, Esfera, Quadrado e Cubo usam dois cliques. Agache e clique com o botão direito para limpar o primeiro ponto ou cancelar uma operação.
- Um bloco colocável na mão secundária tem prioridade. Guarde picaretas, machados ou pás nos nove slots da varinha para destruir ou substituir no Sobrevivência.
- O botão de recuperação usa pontos de XP, à razão de 10 pontos de durabilidade por ponto de experiência.

## Desenvolvimento

```bash
./gradlew releaseBuild
./gradlew runGameTestServer
./gradlew runClient
```

O JAR é gerado em `build/libs/buildwand-1.0.0.jar`. Os sete PNGs aprovados ficam em `src/main/resources/assets/buildwand/textures/item`. `releaseBuild` verifica as dimensões e o canal alfa antes de empacotar.

## Limites da compilação atual

- A pré-visualização é uma estimativa calculada no cliente. O servidor verifica os chunks carregados, as permissões, os materiais, as ferramentas e a validade das posições no momento da execução. Seleções grandes usam um contorno simplificado além dos modelos próximos.
- As operações pulam blocos com entidades de bloco, como baús, e algumas estruturas de múltiplas posições, como camas e portas.
- O histórico de desfazer fica na memória do servidor durante a sessão. Desfazer exige os recursos e o XP recuperados na operação e pode pular posições alteradas, descarregadas ou protegidas. O histórico é limitado para evitar acumular operações grandes.
