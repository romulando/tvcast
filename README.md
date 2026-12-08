# TV Cast

**O app do YouTube da sua TV Box fecha sozinho, trava ou nem abre?**
Com o TV Cast você continua vendo vídeos do YouTube na TV: escolhe o vídeo **no celular** e ele toca
**na TV Box**, sem precisar do app do YouTube da TV.

Feito para aquelas TV Box Android genéricas (MXQ, TX3, "TV-BOX", etc.), mas funciona em qualquer
aparelho Android 5.0 ou mais novo ligado na TV.

![Tela do TV Cast na TV](docs/tela-tv.png)

## Download

**[⬇ Baixar TVCast.apk (última versão)](https://github.com/romulando/tvcast/releases/latest/download/TVCast.apk)**

Depois de instalado, o app **se atualiza sozinho**: ao abrir, ele verifica se há versão nova aqui no
GitHub, baixa e mostra a tela de instalação do Android. É só confirmar **Instalar** no controle.

## Como instalar na TV Box (pelo pendrive)

1. Baixe o `TVCast.apk` no computador e copie para um pendrive.
2. Ligue o pendrive na TV Box e abra o **gerenciador de arquivos** dela (procure "Arquivos" ou
   "File Manager" na lista de apps).
3. Abra o `TVCast.apk` → **Instalar**. Se pedir, permita **instalar de fontes desconhecidas**.
4. Abra o **TV Cast**. A tela acima aparece com o endereço, o QR code e o código de TV.

## Três jeitos de mandar vídeo do celular para a TV

Em todos, o celular precisa estar no **mesmo Wi-Fi** da TV Box (menos no código de TV, que funciona
pela internet).

### 1. Botão "Transmitir" do app do YouTube (Android e iPhone)
No app do YouTube do celular, toque no ícone **Transmitir** (a telinha com ondas) e escolha
**TV Cast**. O vídeo vai para a TV e o celular vira o controle: pausar, avançar, volume e fila.

**Não apareceu na lista?** No YouTube: **Configurações → Assistir na TV → Inserir código de TV** e
digite o código que aparece na tela da TV. Faça isso uma vez; depois a TV Box aparece no botão
Transmitir sempre que o TV Cast estiver aberto.

### 2. Página no navegador do celular
Leia o QR code da TV (ou digite o endereço que aparece nela, tipo `http://192.168.0.15:8080`) no
navegador do celular. No YouTube toque em **Compartilhar → Copiar link**, cole na página e toque em
**Tocar na TV**.

Pela página você também tem fila, histórico, volume e **escolha de qualidade** (Auto, 4K, 1440p,
1080p, 720p, 480p, 360p).

<img src="docs/celular.png" alt="Página de controle no celular" width="320">

> Dica: no navegador do celular use **"Adicionar à tela de início"** para a página virar um ícone de
> app.

### 3. Atalho no iPhone (Compartilhar → Tocar na TV)
No app **Atalhos** do iPhone, crie um atalho que aparece no menu Compartilhar:

1. Novo atalho → ative **"Mostrar na Planilha de Compartilhamento"** (aceitar URLs e Texto).
2. Ação **"Codificar URL"** com a *Entrada do Atalho*.
3. Ação **"Obter Conteúdo do URL"** com `http://IP-DA-TV-BOX:8080/api/play?u=` + o resultado do
   passo 2. O IP é o que aparece na tela da TV.

Depois, no YouTube: **Compartilhar → Mais (…) → Tocar na TV**.

## Controle remoto da TV Box

| Botão | Ação |
|---|---|
| OK / Play-Pause | pausa / continua |
| ◀ ▶ | volta / avança 10 s (segurando, 30 s) |
| Voltar / Stop | para o vídeo |
| Próximo | próximo da fila |

## Perguntas frequentes

**O vídeo não carrega na TV.**
Essas TV Box costumam ter o **Android System WebView** desatualizado (geralmente é o mesmo motivo de
o app do YouTube fechar sozinho). Atualize o "Android System WebView" e tente de novo.

**Alguns vídeos abrem em "modo alternativo".**
Alguns vídeos (principalmente clipes de música) não permitem o player incorporado. Nesses casos o
TV Cast abre o vídeo pelo site do YouTube, em tela cheia, e o controle remoto continua funcionando
(OK pausa, ◀ ▶ voltam/avançam, Voltar sai).

**O vídeo está travando.**
TV Box simples sofrem com vídeo pesado. Por padrão o TV Cast já usa **720p** e o **Modo leve (H.264)**,
que faz o vídeo ser decodificado pelo chip de vídeo da TV Box. Se ainda travar, escolha **480p** na
página do celular. Se a imagem ficar ruim em algum vídeo, desligue o Modo leve.

**"TV Cast" não aparece no botão Transmitir.**
Use o **código de TV** (jeito 1). Alguns roteadores bloqueiam a descoberta automática na rede. Também
vale reservar um IP fixo para a TV Box no roteador, para o endereço não mudar.

**Precisa deixar o app aberto?**
Ele continua rodando em segundo plano e inicia sozinho quando a TV Box liga. Quando chega um vídeo, ele
abre na TV.

## Aviso

Projeto independente, sem ligação com o YouTube ou o Google. O vídeo toca no player oficial do YouTube
para sites. O botão "Transmitir" usa um protocolo do YouTube que não é público (o mesmo das Smart TVs)
e pode parar de funcionar se o YouTube mudar algo. Nesse caso, a página no celular continua
funcionando, e uma atualização do app deve corrigir.

---

## Para desenvolvedores

App Android sem Gradle: Java 8 + `aapt2`/`d8`/`apksigner` direto, sem bibliotecas externas.

```
app/
  AndroidManifest.xml
  assets/tv.html        tela da TV (player do YouTube incorporado)
  assets/phone.html     página de controle do celular
  src/br/tvcast/receiver/
    CastServer.java     servidor HTTP (página, API, DIAL)
    Hub.java            estado central (fila, player, qualidade)
    Lounge.java         receptor do botão Transmitir (YouTube Lounge API)
    Dial.java           descoberta na rede (SSDP/DIAL)
    Updater.java        atualização automática pelas releases do GitHub
tools/                  teste no PC do receptor do botão Transmitir
version.properties      versão (name/code)
build.sh                compila e assina -> TVCast.apk
```

**Compilar** (Windows + Git Bash): JDK 17 e Android SDK (platform 34, build-tools 34.0.0) num caminho
**sem espaços** (padrão `D:\tvcast-tools`, ou defina `TVCAST_TOOLS`), e então:

```
bash build.sh
```

A keystore de assinatura fica fora do repositório (`$TVCAST_TOOLS/tvcast.keystore` + `keystore.pass`).
Guarde as duas: sem elas, versões novas não instalam por cima das antigas.

**Testar o botão Transmitir no PC** (sem TV Box): `bash tools/run-test.sh` e escolha
"TV Cast (PC)" no YouTube do celular, ou use o código de TV que aparece no terminal.

**Publicar uma versão:** aumente `name` e `code` em `version.properties`, rode `bash release.sh`.

O receptor do botão Transmitir foi escrito com base no protocolo implementado pelo projeto aberto
[yt-cast-receiver](https://github.com/patrickkfkan/yt-cast-receiver) (MIT).
