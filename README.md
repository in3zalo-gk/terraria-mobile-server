# Terraria Mobile Server — trabalho incompleto

**Esta é uma base de projeto, não um servidor funcional e não um APK.** Não foi possível compilar o aplicativo neste ambiente por falta de espaço, nem executar o projeto no Moto G8. Não existe runtime incluído ou testado para Android ARM64. A interface mantém o botão de iniciar desativado e não inventa estado nem métricas.

## O que foi feito

- Projeto Android nativo Kotlin, Compose e Material 3, minSdk 26. Painel, console desconectado e edição local de três preferências. A senha não é salva.
- Contrato de motor e controlador de processo com pipes, comandos por stdin, estados e parada solicitada. A implementação de processo é experimental, não está ligada à interface e não inclui runtime. `runtimeVerified` é falso por padrão. Não passe senha para o processo em produção: a implementação experimental recebe senha por argumento, potencialmente visível em metadados do processo.
- Código experimental de armazenamento privado, importação/exportação por URI SAF, exclusão com confirmação do chamador, backups e verificações de caminhos e estrutura inicial do mundo. Ainda não está integrado à interface nem a um serviço. Deve permanecer offline durante operações de arquivo; o bloqueio interno não sincroniza o ciclo de vida do servidor. A validação estrutural não garante que o arquivo inteiro está íntegro.
- Teste independente das regras de arquivo e IDs passou com Kotlin/JVM e fixture sintética. Não é teste em Android, nem validação com mundo real.

## Pesquisa de viabilidade

O pacote oficial 1.4.6.1 tem um executável Linux x86-64, que não roda nativamente no Android ARM64. O `TerrariaServer.exe` do pacote é IL-only; a wiki oficial documenta Mono em Linux não x86, mas isso não demonstra funcionamento no Android/Bionic. O binário Linux x86-64 oficial chegou ao prompt de seleção de mundo em um teste no Linux x86-64, não no celular. Não foi executado um teste de Terraria em ARM64 Android.

Fonte oficial: https://terraria.org/api/download/pc-dedicated-server/terraria-server-1461.zip  
Orientação sobre Mono: https://terraria.wiki.gg/wiki/Server  
Comunicado de compatibilidade: https://forums.terraria.org/index.php?id=3235458

Qualquer integração futura deve validar versão do cliente e servidor, proveniência e integridade dos arquivos, licenças, runtime e dependências nativas, e restrições de execução de binários e serviços no Android. Executar código de diretórios graváveis pelo app pode ser bloqueado em versões recentes do Android; um Linux/Mono de Termux ou proot não integra automaticamente este app e não cumpre, por si só, o objetivo de não abrir Termux. Nenhuma rota foi comprovada aqui.

## Build, se quiser continuar o desenvolvimento

Necessários JDK 17, Android SDK 36, dependências Android/Compose e rede. Abra o projeto no Android Studio e sincronize. Em Unix, `./gradlew assembleDebug` usa um bootstrap de Gradle 8.11.1 com SHA-256 fixado; a compilação não foi verificada. A saída esperada em caso de sucesso é `app/build/outputs/apk/debug/app-debug.apk`. No Windows, use uma instalação Gradle 8.11.1 ou gere o wrapper padrão pelo Android Studio; o script `.bat` incluído não foi testado. Este projeto não contém o arquivo `gradle-wrapper.jar` padrão.

## Pendências essenciais

Runtime real ARM64; integração à UI e serviço foreground com wake lock; instalação e verificação de servidor oficial; gestão de mundos e backups na UI; console real; jogadores; API autenticada; gráficos e métricas; início após boot; recuperação de falhas; testes no Moto G8, rede e execução contínua. Não há garantias 24/7. O app não deve ser usado para hospedar mundos importantes nesta versão.
