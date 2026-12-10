# Meu Android NAS + Meu Android Mine ⛏️

![Meu Android Mine](docs/logo-mine.png)

**Transforme um celular Android antigo em um NAS e em um servidor local de Minecraft Bedrock na sua rede Wi-Fi.**
*Turn an old Android phone into a NAS and a local Minecraft Bedrock server on your Wi-Fi.*

[![Baixar APK](https://img.shields.io/github/v/release/thianmatos/MeuAndroidNAS?label=Baixar%20APK)](https://github.com/thianmatos/MeuAndroidNAS/releases/latest)

**By @thianmatos**

## ⛏️ Servidor local de Minecraft Bedrock (novo!)

1. Instale o APK no celular que vai ser o servidor (Android 64 bits).
2. Abra as configurações (engrenagem) e toque em **Mine?**.
3. Toque em **Ligar servidor Mine** (na primeira vez ele baixa o motor).
4. No Minecraft, logado numa conta Microsoft/Xbox: **Servidores → Adicionar servidor**, endereço mostrado no app, porta **19132**.
5. Para voltar ao NAS: configurações → **NAS?**. Também importa mundos `.mcworld`.

## O que ele faz

-  Site responsivo (computador e celular) para acessar, baixar, enviar e excluir arquivos
-  Prévia de fotos e vídeos, com visualizador que se ajusta à tela e zoom
-  Pastas com cores personalizáveis e contagem de itens
-  Pastas com senha, desbloqueáveis pelo site
-  Acesso pelo Explorador de Arquivos do Windows (WebDAV)
-  Acesso pelo gerenciador de arquivos do celular (FTP/WebDAV)
-  Escolha do armazenamento: interno, cartão SD, pendrive/HD externo ou todos de uma vez
-  Relógio, indicador de bateria e gráfico de armazenamento no app e no site
-  Idiomas: 🇧🇷 Português · 🇺🇸 English · 🇪🇸 Español
-  Mural de mensagens salvo no Dispositivo Android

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
