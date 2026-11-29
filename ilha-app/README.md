# 🏝️ Ilha — dynamic island + central de controle para o Galaxy Tab

App Android (Kotlin puro, sem bibliotecas extras) que deixa uma ilha **sempre ativa** no topo da tela.

## O que ela faz
- **Pílula recolhida:** relógio e bateria. Quando toca música, mostra a faixa; quando chega notificação, mostra um pop-up por alguns segundos.
- **Toque ou deslize para baixo:** vira a central de controle com:
  - campo do **assistente de IA** (Gemini grátis, com pesquisa no Google e fontes; reserva via Groq/OpenRouter)
  - cartão de **música** (capa, ⏮ ⏯ ⏭)
  - **atalhos**: lanterna, Wi-Fi, internet, Bluetooth, Não perturbe, rotação, som/vibrar/silencioso, volume, câmera, calculadora, timer, ajustes…
  - barras de **brilho** e **volume**
  - últimas **notificações**
- **Toque e segure:** abre as configurações.
- **Tudo personalizável:** tamanho, posição, cor, opacidade, arredondamento, o que aparece, quais atalhos e em que ordem, colunas, personalidade da IA.
- Liga sozinha quando o tablet reinicia.

## Gerar o APK sem instalar nada (GitHub)
1. Crie um repositório no GitHub e envie todos os arquivos desta pasta (inclusive a pasta oculta `.github`).
2. Abra a aba **Actions**. O build "Gerar APK" roda sozinho, em uns 5 minutos.
3. Entre no build concluído, baixe o artefato **Ilha-apk** (vem em .zip) e extraia o `app-debug.apk`.
4. Instale no tablet. Se o Android pedir, permita a instalação de fontes desconhecidas.

## Ou pelo Android Studio
Abra a pasta, espere o Gradle sincronizar e clique em ▶ Run com o tablet conectado (depuração USB ligada).

## Primeiro uso
1. Abra **Ilha** e libere as permissões listadas (✅/⚠️).
2. Se alguma estiver cinza: Configurações → Apps → Ilha → ⋮ → **Permitir configurações restritas**.
3. Coloque a bateria da Ilha como **Sem restrições**, para a Samsung não fechar o app.
4. Cole a chave grátis do Gemini (https://aistudio.google.com/apikey) na seção de IA.
5. Ligue **Ilha ativa**.

## Arquivos
| Arquivo | Função |
|---|---|
| `IslandService.kt` | Serviço em primeiro plano, janela flutuante, atalhos, mídia, bateria |
| `IslandView.kt` | Pílula, animação e painel da central |
| `SettingsActivity.kt` | Tela de personalização |
| `AiClient.kt` | Gemini + reserva compatível com OpenAI |
| `NotifListener.kt` | Lê notificações e sessões de música |
| `Config.kt` / `Tiles.kt` | Preferências e lista de atalhos |
