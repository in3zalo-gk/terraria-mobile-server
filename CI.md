# CI Android hospedada

A branch `desenvolvimento-ci` possui um workflow de desenvolvimento com JDK 17 e Android SDK 36. Ele verifica o bloqueio de segurança JNI, executa testes unitários e lint, e tenta compilar um APK de depuração. O APK gerado, se houver, é apenas um artefato temporário do GitHub Actions, não uma release nem um servidor funcional.

Não são enviados arquivos do Terraria, mundos, segredos ou keystores. Os testes de lógica usam fixtures e não validam a execução do Terraria ou do Mono no Android. O projeto ainda precisa de motor compatível, integração e testes em dispositivo real.
