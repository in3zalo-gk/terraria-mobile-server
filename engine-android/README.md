# Diagnóstico Mono/JNI experimental — Terraria Android ARM64

## Resultado desta etapa

A execução foi colocada em **fail-closed**: `MonoServerBridge.runServer()` agora só devolve um diagnóstico `REFUSED`; não faz `dlopen`, não inicializa Mono, não abre assembly e não chama `mono_jit_exec`. O argumento de confirmação continua sendo exigido, mas não libera execução. `native/CMakeLists.txt` não linka nem empacota o runtime pack; `build-arm64.sh`, quando há NDK, compila e estagia apenas o shim diagnóstico. Nenhuma alteração foi feita fora de `engine-android/` e nenhum conteúdo Terraria foi copiado.

Esta mudança remove uma premissa perigosa do host anterior: a presença de um `mscorlib.dll` arbitrário não demonstra que existe um perfil desktop completo ou que o runtime pode ser hospedado standalone. O simples fato de exportar símbolos Mono também não valida ABI, contrato de embedding, conjunto de assemblies, inicialização nem execução.

## Fontes oficiais e avaliação

- O diretório `runtime/arm64-v8a/` contém somente bibliotecas nativas do pacote oficial NuGet [`Microsoft.NETCore.App.Runtime.Mono.android-arm64` 10.0.15](https://www.nuget.org/packages/Microsoft.NETCore.App.Runtime.Mono.android-arm64/10.0.15), com notices/licenças preservados. A nota oficial do release 10.0.15 lista o pacote: https://github.com/dotnet/core/blob/main/release-notes/10.0/10.0.15/10.0.15.md. O hash verificado de `libmonosgen-2.0.so` é `704f433de14a69f67e1eb098b4e2cdb1e35984741f8eeeb0975d6f8d2d6789a3`. A própria página NuGet diz para não referenciar diretamente o pacote: é consumido pelo SDK quando o projeto tem target .NET. Isso é um runtime pack para o workload .NET Android, não uma instalação Mono autônoma nem distribuição do perfil desktop clássico que o servidor requer. Estes binários ficam apenas como material de auditoria nesta pasta e não são incluídos no staging do APK.
- A documentação oficial do Xamarin/.NET Android descreve assemblies e bibliotecas Mono como partes do aplicativo Android construído/empacotado pelo workload; os runtime packs Android e o armazenamento de assemblies são consumidos pelo próprio build do workload. Ela não documenta este uso como host standalone de `TerrariaServer.exe` via `dlopen`/`mono_jit_exec`:
  - https://github.com/xamarin/xamarin-android/blob/main/Documentation/workflow/DevelopmentTips.md#finding-mono-runtime-packs
  - https://learn.microsoft.com/en-us/dotnet/android/building-apps/build-process
  - https://learn.microsoft.com/en-us/dotnet/android/building-apps/build-properties
- A rota suportada concreta é criar/recompilar um aplicativo .NET for Android (target apropriado, ARM64) com o SDK oficial e publicar o aplicativo inteiro pelo workload; isso **não** torna compatível um EXE Terraria clássico já compilado para desktop/Mono. Seria preciso ter o código-fonte/licença e portar/retargetar o servidor e suas dependências para APIs Android/.NET suportadas. Sem o código e sem auditoria de compatibilidade, não é uma rota de execução plug-and-play.
- Nenhuma distribuição oficial localizada fornece, neste ambiente, um perfil desktop Mono Android ARM64 pronto para hospedar esse binário clássico como processo gerenciado standalone. Portanto não houve download extra: baixar outro runtime pack repetiria a incompatibilidade conhecida. Nenhum Terraria proprietário foi redistribuído.

## ABI, riscos e limites

- Bibliotecas de referência existentes: ELF64 AArch64 (`arm64-v8a`). Isso comprova apenas arquitetura/forma dos binários, não compatibilidade com a ABI Android do aparelho, linker namespace, dependências, runtime ou assemblies gerenciadas.
- O host anterior usava `mono_jit_init_version`, `mono_set_dirs`, `mono_config_parse`, `mono_domain_assembly_open` e `mono_jit_exec` em runtime Mono 10 do workload, sem contrato de embedding standalone validado. O teste de `mscorlib.dll` não bastava. Essas chamadas foram removidas do caminho ativo.
- O shim continua não conectado ao app principal/UI/serviço. Ainda faltam uma distribuição com suporte explícito à hospedagem standalone e perfil adequado, validação de assemblies/referências do servidor, build NDK, instalação e teste em dispositivo ARM64 Android. Não há dispositivo conectado; nenhum início de servidor, JIT/interpreter, rede, mundo ou save foi testado. Não afirmar que o servidor roda.
- Não incluir EXE, DLL, ZIP, mundos ou outros arquivos Terraria. O usuário precisa obter os arquivos do servidor de fonte legítima e observar os termos aplicáveis.

## Testes host

```sh
cd output/terraria-mobile-server/engine-android
./tests/verify-runtime.sh       # auditoria do pack referencial, não o carrega
./tests/test-runtime-gate.sh    # prova que o shim sempre recusa, sem Mono
./tests/check-sources.sh        # sintaxe Java/JNI C; requer JDK
```

`build-arm64.sh` requer NDK oficial e CMake; produz só o shim diagnóstico, não APK.
