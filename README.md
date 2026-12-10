<div align="center">

<img src="https://upload.wikimedia.org/wikipedia/commons/8/8c/SENAI_S%C3%A3o_Paulo_logo.png" alt="Logo SENAI" width="300" />

# MarianaSRA
### **Sistema de Registro e Frequência Acessível**

*Plataforma inclusiva e automatizada para controle de presença e pontualidade de alunos no SENAI, projetada nativamente com interatividade total por voz (reconhecimento via microfone e áudio-guia em tempo real).*

[![SENAI](https://img.shields.io/badge/SENAI-Qualidade_de_Vida-e3262e?style=for-the-badge)](https://www.sp.senai.br/)
[![Java](https://img.shields.io/badge/Java-21-1a365d?style=for-the-badge&logo=openjdk)](https://www.oracle.com/java/)
[![Spring Boot](https://img.shields.io/badge/Spring_Boot-4.x-6db33f?style=for-the-badge&logo=springboot)](https://spring.io/projects/spring-boot)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-Neon-336791?style=for-the-badge&logo=postgresql)](https://neon.tech/)

---

</div>

## 👥 Equipe do Projeto Integrador

- **João Demutti**
- **Lucas Daniel**
- **Murilo Abila**
- **Murilo Amorim**
- **Nícolas Maciel**
- **Thiago Caetano**

---

## 📌 Sobre o Projeto

O **MarianaSRA** foi concebido no âmbito do **SENAI** para modernizar o atendimento no setor de Qualidade de Vida escolar, eliminando os gargalos do registro manual em papel e prevenindo perdas de tempo nas aulas.

O grande diferencial da aplicação é a sua **autonomia por voz para alunos com deficiência visual ou baixa visão**, integrando o programa **Incluir para Evoluir**. O sistema evoluiu do modelo tradicional por teclado para uma **interação 100% por microfone (Speech-to-Text)**, permitindo que o aluno dite suas informações e veja o formulário ser preenchido automaticamente pela aplicação.

---

## 🎨 Identidade Visual SENAI

O sistema adota estritamente os padrões visuais da marca SENAI na sua interface de usuário:

| Elemento | Cor / Código Hex | Aplicação no Sistema |
| :--- | :--- | :--- |
| **Vermelho SENAI** | `#E3262E` | Botões de ação principal (`btn-submit`), destaques e alertas |
| **Azul Institucional** | `#1A365D` | Barra de rodapé e cabeçalhos de destaque |
| **Cinza Neutro** | `#F4F6F9` | Fundo das telas e áreas de descanso visual |
| **Branco Neve** | `#FFFFFF` | Cartões centrais de formulário e conteúdos |

---

## ✨ Funcionalidades Principais

- 🪪 **Ponto pela carteirinha:** o aluno lê o **QR Code** ou o **código de barras** (CPF) da carteirinha pela câmera do celular ou do computador, escolhe **Atraso** ou **Saída Adiantada** e envia. Na primeira leitura do QR, o sistema pede o código de barras e vincula o QR ao aluno. Se o código de barras não for lido (webcam de foco fixo), a administração vincula ali mesmo digitando o CPF e um código do app autenticador (de uso único, sem abrir sessão).
- 🔊 **Resultado sempre falado:** o nome do aluno (ou "aluno não encontrado") é falado a cada leitura, com ou sem o modo de acessibilidade.
- 🎙️ **Modo de acessibilidade por voz:** ativado pela Barra de Espaço na tela inicial. O assistente pede para abrir a câmera, fala o nome do aluno, pergunta o tipo de registro por voz e confirma o envio.
- 📥 **Importação de alunos por planilha** (.xlsx, .xls ou .csv, compatível com a exportação do SGSET). Idempotente: importar de novo não duplica nada.
- 💾 **Backup em planilha:** exporta alunos, carteirinhas e registros num .xlsx (protegido por senha), que pode ser importado de volta para restaurar ou levar a outro computador. Backup automático semanal por e-mail, com limpeza dos registros antigos da nuvem.
- 📈 **Painel de registros** (estilo BI): indicadores com variação em relação ao período anterior, destaques calculados, registros por dia, alunos e turmas com mais registros, horário, dia da semana e mapa de calor dia × hora. Filtros de período, tipo, curso e turma; clicar numa barra, coluna ou célula filtra o painel inteiro. Cada gráfico tem visão em tabela, e os registros filtrados saem em CSV. Planilhas de backup podem ser somadas à análise (lidas pelo servidor sem importar nada) para ver períodos que já saíram da nuvem. Gráficos em SVG/HTML próprios, sem biblioteca externa. [Prévia com dados fictícios](docs/painel.png).
- 📊 **Relatório** de registros para a gestão escolar.
- 🔐 **Administração protegida** pelo código de um app autenticador (Google/Microsoft Authenticator). Novos apps são cadastrados pela própria tela com a senha mestra. Erros de login ficam no banco e bloqueiam o acesso por um tempo (5 por IP em 15 min, 10 por hora, 30 por dia).

---

## 🛠️ Stack Técnica

| Camada | Tecnologias Utilizadas |
| :--- | :--- |
| **Frontend** | HTML5, CSS3 (Estilo SENAI), JavaScript puro, servidos pelo Spring Boot |
| **Leitura de códigos** | API `BarcodeDetector` do navegador ou ZXing em WebAssembly (`barcode-detector`), sem CDN |
| **Acessibilidade por Voz** | Web Speech API (`SpeechRecognition` e `SpeechSynthesis`) |
| **Backend** | Java 21, Spring Boot 4, Spring Data JPA, Apache POI |
| **Banco de Dados** | PostgreSQL (Neon) em produção; MySQL ou H2 localmente |
| **Hospedagem** | Render (Docker), deploy automático a partir da `main`; ou VM própria com Docker Compose + Caddy (HTTPS), veja [docs/deploy-vm.md](docs/deploy-vm.md) |

---

## 🚀 Como Executar

### Localmente
Pré-requisitos: Java 21 e um MySQL local (ou ajuste `SPRING_DATASOURCE_*` para outro banco).

```bash
cd Proto/back
./mvnw spring-boot:run
```

A aplicação sobe em `http://localhost:8080`. A câmera só funciona em `localhost` ou em HTTPS.

Testes:

```bash
cd Proto/back
./mvnw test
```

### Variáveis de ambiente (Render)

| Variável | Para quê |
| :--- | :--- |
| `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD` | Banco (Neon) |
| `AUTH_SENHA` | **Senha mestra** (12+ caracteres): só para cadastrar apps autenticadores. Para entrar basta o código do app |
| `BREVO_API_KEY` **ou** `RESEND_API_KEY` | Envio do backup por e-mail por API (o Render gratuito bloqueia SMTP). A **Brevo** entrega em qualquer e-mail (o remetente é o e-mail da conta Brevo). A Resend, sem domínio próprio, só entrega no e-mail da conta Resend. Com as duas, usa a Brevo |

Sem `AUTH_SENHA`, a administração fica fechada.

### Primeiro acesso
1. Abra `/login.html` → **Cadastrar app autenticador** → senha mestra + nome → leia o QR Code no Google/Microsoft Authenticator → confirme com o código.
2. Em **Configurações**, defina a senha das planilhas de backup, o e-mail de destino (com a Resend sem domínio, o e-mail da sua conta Resend; com a Brevo, informe também o remetente verificado) e os prazos.

Cada pessoa cadastra o próprio app; remover um app em Configurações corta o acesso dele. Trocar a senha mestra exige cadastrar os apps e a senha das planilhas de novo (eles ficam criptografados com uma chave derivada dela).

O workflow `.github/workflows/acordar-render.yml` acessa o site uma vez por dia para o Render gratuito acordar e o backup semanal rodar.
