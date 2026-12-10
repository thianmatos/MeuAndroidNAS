# Meu Android NAS 🤖

Transforme um Dispositivo Android em um NAS na sua rede Wi-Fi.

**By @thianmatos**

## O que ele faz

- 📁 Site responsivo (computador e celular) para acessar, baixar, enviar e excluir arquivos
- 🖼️ Prévia de fotos e vídeos, com visualizador que se ajusta à tela e zoom
- 🎨 Pastas com cores personalizáveis e contagem de itens
- 🔒 Pastas com senha, desbloqueáveis pelo site
- 🪟 Acesso pelo Explorador de Arquivos do Windows (WebDAV)
- 📱 Acesso pelo gerenciador de arquivos do celular (FTP/WebDAV)
- 💾 Escolha do armazenamento: interno, cartão SD, pendrive/HD externo ou todos de uma vez
- 🔋 Relógio, indicador de bateria e gráfico de armazenamento no app e no site
- 🌐 Idiomas: 🇧🇷 Português · 🇺🇸 English · 🇪🇸 Español
- 💬 Mural de mensagens salvo no Dispositivo Android

## Como usar

1. Instale o APK (veja a aba **Releases**).
2. Abra o app, permita o acesso aos arquivos e toque em **Ligar servidor**.
3. Em outro Dispositivo na mesma rede Wi-Fi, abra o endereço mostrado no app e digite a senha de acesso.

### Windows
Explorador de Arquivos → Mapear unidade de rede → `http://IP-DO-DISPOSITIVO:8080/dav`
Usuário: `nas` · Senha: a senha de acesso do app.

### Gerenciador de arquivos do celular
Adicione um armazenamento de rede FTP: `ftp://IP-DO-DISPOSITIVO:2121`
Usuário: `nas` · Senha: a senha de acesso do app.

## Segurança

O servidor funciona apenas na rede local. Não exponha as portas 8080/2121 para a internet.

## Código-fonte

- `src/` — código Java do app e do servidor
- `res/` — ícones e recursos
- `AndroidManifest.xml` — manifesto do app

Requer Android 6.0 ou superior.
