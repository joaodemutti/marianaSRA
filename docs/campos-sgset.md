# Campos do relatório acadêmico do SGSET

Campos visíveis nos prints da tela de relatório do SGSET (Gestão dos Serviços
Educacionais e Tecnológicos, `Academico.aspx`), na unidade CFP 106 – Escola SENAI
"Mariano Ferraz". Foram transcritos das fotos. Onde a foto está borrada, o nome
pode ter pequenas diferenças em relação ao sistema.

A tela tem duas partes:

1. **Colunas do relatório** (caixas de seleção): o que sai na planilha exportada.
2. **Filtros de busca**: o que restringe quais alunos entram no relatório.

Legenda: 🔑 = identificador (código ou número que aponta para um registro único).

---

## Identificadores encontrados

### Do aluno (servem para identificar a pessoa)

| Campo | Onde aparece | Observação |
|---|---|---|
| 🔑 **Nº de Matrícula (RA)** | Filtro "Nº Matrícula"; já vem marcado em *Colunas → Seleção* | ID do aluno no próprio SGSET (8 dígitos). Na escola, "RA" e "Nº de Matrícula" são o mesmo número. É a coluna padrão do relatório, então é a chave mais confiável para cruzar dados. O nosso sistema já importa esse campo (`Aluno.matricula`). |
| 🔑 **CPF** | Coluna (Dados do Aluno) | Documento nacional, único por pessoa. É o valor do código de barras da carteirinha, e o sistema já usa CPF (`Aluno.cpf`). |
| 🔑 **Nº RA (SEE)** | Coluna (Dados do Aluno) | Coluna separada no SGSET, ligada à Secretaria Estadual de Educação. O "RA" usado no dia a dia da escola é o Nº de Matrícula (linha acima); esta coluna só deve vir preenchida para quem tem vínculo com a rede estadual (ex.: Novo Ensino Médio). |
| 🔑 **E-mail Google Educacional** | Coluna (Dados do Aluno) | E-mail institucional do aluno; costuma ser único. |
| 🔑 **NIF do Funcionário** | Coluna (Dados do Aluno) | Número de identificação de funcionário (para aluno que também é funcionário). Não identifica alunos em geral. |
| Nome Social | Coluna (Dados do Aluno) | Não é ID, mas deve ser exibido no lugar do nome quando existir. |

Não aparece nos prints nenhum campo com o **número do RG**, só "Estado emissor
do RG" e "Data de emissão do RG". "Número da residência" é o número do
endereço, não um documento. O começo da lista de colunas de *Dados do Aluno*
não aparece nos prints (a foto 2 começa em "Data da Última Frequência"), então
podem existir lá outros campos, como Nome, Data de Nascimento, RG e Sexo.

### Do curso, turma e proposta

| Campo | Seção |
|---|---|
| 🔑 Código do Curso | Dados do Curso (coluna e filtro) |
| 🔑 Turma (código da turma) | Dados da Turma (coluna e filtro) |
| 🔑 Nº Proposta | Dados da Turma |
| 🔑 Nº Classe (SEE) | Dados da Turma |
| 🔑 Escola Móvel (Cód e Nome) | Dados da Fase Escolar |
| 🔑 Documento do Docente | Dados da Fase Escolar |
| 🔑 E-mail Google do Docente / do Componente | Dados da Fase Escolar |
| 🔑 Cupom Marketplace / Voucher | Dados do Aluno |
| 🔑 Registro da certificação (pós-graduação): número, livro e folha | Dados do Aluno |

### De empresas

| Campo | Seção |
|---|---|
| 🔑 CNPJ | Empresa Contratante do Aprendiz, Responsável Financeiro, Principal da Proposta |
| 🔑 CNPJ da Empresa Vinculada ao Atendimento Corporativo | Dados do Aluno |
| 🔑 Nº da Proposta Intercompany SESI | Empresa Responsável Financeiro |
| 🔑 Nº da Proposta de Atendimento | Empresa Principal da Proposta de Atendimento |
| 🔑 Empresa (código, nos filtros) | Filtros das três empresas (campo de código + lupa) |

## Carteirinha do aluno

- **Código de barras:** traz o **CPF** (11 dígitos). Serve direto para o ponto.
- **QR Code:** traz um número de 20 dígitos no formato `9` + `000000000` + 10
  dígitos (ex.: `9 000000000 21008xxxxx`). Foi comparado com o nome, o CPF e o
  Nº de Matrícula de um aluno: não contém nem é calculado a partir de nenhum
  deles. Os testes cobriram recortes, inclusive "6 dígitos do CPF", contas
  simples e funções de hash comuns (CRC32, MD5, SHA, `hashCode`). É um código
  de cadastro do emissor da carteirinha; para usá-lo é preciso uma tabela
  "código → aluno" ou um vínculo feito no primeiro uso.

**Recomendação para o ponto:** identificar o aluno pelo **CPF** (código de
barras) ou pelo **Nº de Matrícula**. São os dois campos que o
SGSET exporta para todos os alunos e que o sistema já guarda na importação.

---

## 1. Colunas do relatório

### Dados do Aluno (parcial: o começo da lista não aparece nos prints)

| | | |
|---|---|---|
| Data da Última Frequência | Motivo Desligamento | Categoria Desligamento |
| Justificativa Desligamento | Raça | Escolaridade |
| Matrícula Nova | AE/AD | Data de Conclusão |
| Último Termo | Situação Ocupacional | 🔑 CPF |
| Portador N. Especiais | País Nascimento | Nacionalidade |
| Atend. Corporativo | Articulação SENAI-SESI | Naturalidade |
| 🔑 E-mail Google Educacional | Escola SESI | PDP Autorizado |
| 🔑 NIF do Funcionário | Declaração Baixa Renda | Bolsa PRONATEC |
| Proj. Rede-SEE | Origem do Aluno | Encaminhado por |
| Data de Início do Contrato de Aprend. | Data de Término do Contrato de Aprend. | Bolsa IEF |
| Bolsa Monitoria | Bolsa Iniciação Científica | Bolsa Funcionário |
| Financiamento Estudantil | Prática profissional na empresa com guia de aprendizagem | Tipo de Pagamento |
| Situação do Pagamento da Primeira Parcela | Empresa Vinculada ao Atendimento Corporativo | 🔑 CNPJ da Empresa Vinculada ao Atendimento Corporativo |
| 🔑 Nº RA (SEE) | Data da Inscrição | Matrícula via Marketplace / Voucher |
| 🔑 Cupom Marketplace / Voucher | Aceites LGPD | Carga horária informada no desligamento |
| Data da colação de grau | Data da entrega da monografia | Nome Social |
| Data de Início do Estágio | Data de Término do Estágio | Carga Horária de Estágio |
| Empresa Vinculada ao Estágio | Cadastro no Seguro | Itinerário de Formação |
| Data de integralização | 🔑 Registro da certificação (pós-graduação): número, livro e folha | Estado emissor do RG |
| Data de emissão do RG | Número da residência | Projeto Itinerário de Formação Técnica e Profissional |

### Dados do Curso

| | | |
|---|---|---|
| Nível | Tipo de Curso | Curso |
| GR | Escola | Carga Horária |
| Área DCN | Área do Curso | Segmento de Área do Curso |
| Requisito Idade/Escolaridade | Data de Vigência | Nº de Alunos |
| Alterações no Nº de Alunos | Etiquetas Vinculadas | 🔑 Código do Curso |

### Dados da Turma

| | | |
|---|---|---|
| 🔑 Turma | Turno | Termo |
| Tipo de Atendimento | Convênio | Estratégia |
| Data de Início Prevista | Data de Fim Prevista | Data de Início Realizada |
| Data de Fim Realizada | Horário Inicial | Horário Final |
| 🔑 Nº Proposta | Nº Estimado Matrículas | Nº Matrículas |
| Local de Realização | Carga Horária da Turma | Situação |
| Modalidade | Preço por Participante | 🔑 Nº Classe (SEE) |
| Concede Matrícula de Bolsa 499 | Parceria Novo Ensino Médio | Meu Senai Habilitado |
| Qtde de Termos do Curso | Grade Utilizada no Curso | Dias de Aula |

### Dados da Fase Escolar

| | | |
|---|---|---|
| Componente | Nota Final | Status da Avaliação |
| Docente | 🔑 Documento do Docente | Respons. Docente |
| Avaliação do Conselho | Número de Faltas | Frequência |
| Resultado Final | Aulas Ministradas | Ocorrências |
| Nota 1 | Nota 2 | Unidades Didáticas Concluídas FIC |
| 🔑 Escola Móvel (Cód e Nome) | Estratégia | Carga Horária do Componente Curricular |
| Carga Horária da Escola Móvel | Finalização do Docente | |
| 🔑 E-mail Google do Docente | 🔑 E-mail Google do Componente | Média Geral |

### Dados da Empresa Contratante do Aprendiz

| | | |
|---|---|---|
| Empresa | 🔑 CNPJ | Contato |
| Porte | N.º de Empregados | CNAE - Seção |
| CNAE - Divisão | CNAE - Grupo | CNAE - Classe |
| Endereço | Município | UF |
| Empresa Contribuinte | | |

### Dados da Empresa Responsável Financeiro

| | | |
|---|---|---|
| Empresa | 🔑 CNPJ | Contato |
| Porte | N.º de Empregados | CNAE - Seção |
| CNAE - Divisão | CNAE - Grupo | CNAE - Classe |
| Endereço | Município | UF |
| Empresa Contribuinte | 🔑 Nº da Proposta Intercompany SESI | Valor da Proposta Intercompany SESI |

### Dados da Empresa Principal da Proposta de Atendimento

| | | |
|---|---|---|
| Empresa | 🔑 CNPJ | Contato |
| Porte | N.º de Empregados | CNAE - Seção |
| CNAE - Divisão | CNAE - Grupo | CNAE - Classe |
| Endereço | Município | UF |
| Empresa Contribuinte | Valor da Proposta | 🔑 Nº da Proposta de Atendimento |

---

## 2. Filtros de busca

`(*)` = campo marcado com asterisco na tela.

### Dados do Curso
- Gerência Regional (lista)
- Escola (lista; vem preenchida com "106 - MARIANO FERRAZ")
- Tipo de Atendimento (lista)
- Tipo de Curso (lista)
- Característica do Curso (lista)
- Etiquetas Vinculadas (lista)
- Título Curso (*) (texto)
- 🔑 Código do Curso (texto)
- Carga Horária (De / Até)

### Dados da Turma
- 🔑 Turma (texto)
- Turno (lista)
- Termo (texto)
- Situação da Turma (lista)
- Data Prevista (De / Até)
- Data Realizada (De / Até)
- Local de Realização (lista)
- Carga Horária (De / Até)
- Modalidade (lista)

### Dados do Aluno
- Nome do Aluno (*) (texto)
- 🔑 Nº Matrícula (texto)
- Data de Nascimento (De / Até)
- Sexo (Feminino / Masculino / Ambos)
- Nacionalidade, País Nascimento, País, Estado, Município (listas)
- Situação (caixas): Ativo, Concluído, Cancelado, Anulado, Transferido,
  Insc. Canc., Desist. Formal, Desist. Não Formal, Pausa COVID, Trancamento
- Cursando (lista)
- Aluno Novo (lista)
- Sit. Ocupacional (lista)
- Atend. Corporativo (lista)
- Articulação SENAI-SESI (lista)
- Faixa de Salário (lista)
- PDP Autorizado (lista)
- Decl. Baixa Renda (lista)
- Bolsa PRONATEC (lista)
- Projeto Rede-SEE (lista)
- Prática profissional na empresa com guia de aprendizagem (lista)

### Dados da Fase Escolar
- Componente (*) (texto)
- Status Final (lista)
- Situação do Aluno (lista)
- Ocorrências (De / Até)

### Dados da Empresa do contrato de aprendizagem
- 🔑 Empresa (código + nome, com busca pela lupa)
- Seção (lista)
- Divisão (lista)

### Dados da Empresa responsável financeiro
- 🔑 Empresa (código + nome, com busca pela lupa)
- Seção (lista)
- Divisão (lista)

### Dados da Empresa Principal da Proposta de Atendimento
- 🔑 Empresa (código + nome, com busca pela lupa)
- Seção (lista)
- Divisão (lista)

### Colunas
- **Seleção**: colunas escolhidas (vem com "Nº de Matrícula" por padrão)
- **Ordenação**: ordem das colunas no relatório
