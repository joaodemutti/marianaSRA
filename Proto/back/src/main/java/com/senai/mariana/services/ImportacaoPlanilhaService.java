package com.senai.mariana.services;

import com.senai.mariana.models.Aluno;
import com.senai.mariana.models.RegistroAtraso;
import com.senai.mariana.models.Turma;
import com.senai.mariana.repositories.AlunoRepository;
import com.senai.mariana.repositories.RegistroAtrasoRepository;
import com.senai.mariana.repositories.TurmaRepository;
import org.apache.poi.EncryptedDocumentException;
import org.apache.poi.ss.usermodel.*;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.io.BufferedReader;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.*;

/**
 * Serviço responsável por importar alunos e turmas a partir de planilhas (.xlsx, .xls ou .csv).
 * Colunas esperadas: Nº de Matrícula, Nome, CPF, Tipo de Curso, Curso, Turma.
 * Opcional: Código da Carteirinha (restaura o vínculo do QR Code).
 *
 * Também aceita o arquivo de backup do próprio sistema (abas "Alunos" e
 * "Registros", inclusive protegido por senha): os registros de ponto que
 * ainda não existem são inseridos, os que já existem são ignorados.
 *
 * A importação é idempotente: importar a mesma planilha de novo não cria nem
 * altera nada (os alunos aparecem como "sem alterações"). Os alunos são
 * localizados por CPF ou matrícula, e dados que não vêm da planilha (como o
 * código da carteirinha e os registros de ponto) são preservados.
 */
@Service
public class ImportacaoPlanilhaService {

    private static final int TAMANHO_MAXIMO_CODIGO_CARTEIRINHA = 64;

    private final TurmaRepository turmaRepository;
    private final AlunoRepository alunoRepository;
    private final RegistroAtrasoRepository registroRepository;
    /** Senha das planilhas de backup, usada quando a tela não informa outra. */
    private final ConfiguracaoService config;

    public ImportacaoPlanilhaService(TurmaRepository turmaRepository, AlunoRepository alunoRepository,
                                     RegistroAtrasoRepository registroRepository, ConfiguracaoService config) {
        this.turmaRepository = turmaRepository;
        this.alunoRepository = alunoRepository;
        this.registroRepository = registroRepository;
        this.config = config;
    }

    /** Abas lidas da planilha: alunos (obrigatória) e registros (só no arquivo de backup). */
    private record Planilha(List<List<String>> alunos, List<List<String>> registros) {
    }

    @Transactional
    public Map<String, Object> importar(MultipartFile arquivo) throws IOException {
        return importar(arquivo, null);
    }

    @Transactional
    public Map<String, Object> importar(MultipartFile arquivo, String senhaArquivo) throws IOException {
        if (arquivo == null || arquivo.isEmpty()) {
            throw new IllegalArgumentException("Nenhum arquivo foi enviado.");
        }

        String nomeArquivo = Optional.ofNullable(arquivo.getOriginalFilename()).orElse("").toLowerCase(Locale.ROOT);
        Planilha planilha = nomeArquivo.endsWith(".csv")
                ? new Planilha(lerCsv(arquivo.getInputStream()), null)
                : lerExcel(arquivo.getBytes(), senhaArquivo);
        List<List<String>> linhas = planilha.alunos();

        if (linhas.isEmpty()) {
            throw new IllegalArgumentException("A planilha está vazia.");
        }

        Map<String, Integer> indices = mapearCabecalho(linhas.get(0));
        validarColunasObrigatorias(indices);

        int inseridos = 0;
        int atualizados = 0;
        int semAlteracao = 0;
        int turmasCriadas = 0;
        int linhasLidas = 0;
        List<Map<String, Object>> erros = new ArrayList<>();
        Map<String, Turma> cacheTurmas = new HashMap<>();
        // Linha da planilha em que cada CPF/matrícula apareceu primeiro.
        Map<String, Integer> linhaPorCpf = new HashMap<>();
        Map<String, Integer> linhaPorMatricula = new HashMap<>();

        for (int i = 1; i < linhas.size(); i++) {
            List<String> linha = linhas.get(i);
            int numeroLinha = i + 1;

            String matricula = valorColuna(linha, indices.get("matricula"));
            String nome = valorColuna(linha, indices.get("nome")).replaceAll("\\s+", " ");
            String cpfRaw = valorColuna(linha, indices.get("cpf"));
            String tipoCurso = valorColuna(linha, indices.get("tipoCurso"));
            String curso = valorColuna(linha, indices.get("curso"));
            String codigoTurma = valorColuna(linha, indices.get("turma"));
            String codigoCarteirinha = valorColuna(linha, indices.get("carteirinha"));

            if (matricula.isEmpty() && nome.isEmpty() && cpfRaw.isEmpty()
                    && tipoCurso.isEmpty() && curso.isEmpty() && codigoTurma.isEmpty()) {
                continue;
            }

            linhasLidas++;
            String cpf = normalizarCpf(cpfRaw);

            String erroValidacao = validarLinha(matricula, nome, cpf, tipoCurso, curso, codigoTurma);
            if (erroValidacao != null) {
                erros.add(criarErro(numeroLinha, erroValidacao));
                continue;
            }

            // Mesmo aluno repetido na planilha: só a primeira linha vale, senão o
            // resultado dependeria da ordem das linhas.
            Integer linhaAnterior = linhaPorCpf.containsKey(cpf) ? linhaPorCpf.get(cpf) : linhaPorMatricula.get(matricula);
            if (linhaAnterior != null) {
                erros.add(criarErro(numeroLinha, "Aluno repetido na planilha (mesmo CPF ou matrícula da linha "
                        + linhaAnterior + "). Linha ignorada."));
                continue;
            }
            linhaPorCpf.put(cpf, numeroLinha);
            linhaPorMatricula.put(matricula, numeroLinha);

            String chaveTurma = (tipoCurso + "|" + curso + "|" + codigoTurma).toLowerCase(Locale.ROOT);
            Turma turma = cacheTurmas.get(chaveTurma);
            if (turma == null) {
                Optional<Turma> existente = turmaRepository
                        .findByTipoCursoIgnoreCaseAndCursoIgnoreCaseAndCodigoTurmaIgnoreCase(tipoCurso, curso, codigoTurma);
                if (existente.isPresent()) {
                    turma = existente.get();
                } else {
                    turma = turmaRepository.save(new Turma(tipoCurso, curso, codigoTurma));
                    turmasCriadas++;
                }
                cacheTurmas.put(chaveTurma, turma);
            }

            Optional<Aluno> porCpf = alunoRepository.findByCpf(cpf);
            Optional<Aluno> porMatricula = alunoRepository.findByMatricula(matricula);

            if (porCpf.isPresent() && porMatricula.isPresent()
                    && !porCpf.get().getId().equals(porMatricula.get().getId())) {
                erros.add(criarErro(numeroLinha, "Conflito: CPF e matrícula pertencem a alunos diferentes no banco."));
                continue;
            }

            Aluno aluno = porCpf.or(() -> porMatricula).orElse(null);

            // Código da carteirinha (backup): vazio não mexe no vínculo atual.
            String codigoParaVincular = null;
            if (!codigoCarteirinha.isEmpty()) {
                Optional<Aluno> dono = codigoCarteirinha.length() > TAMANHO_MAXIMO_CODIGO_CARTEIRINHA
                        ? Optional.empty() : alunoRepository.findByCodigoCarteirinha(codigoCarteirinha);
                if (codigoCarteirinha.length() > TAMANHO_MAXIMO_CODIGO_CARTEIRINHA) {
                    erros.add(criarErro(numeroLinha, "Código da carteirinha muito longo; vínculo não restaurado."));
                } else if (dono.isPresent() && (aluno == null || !dono.get().getId().equals(aluno.getId()))) {
                    erros.add(criarErro(numeroLinha, "Código da carteirinha já pertence a "
                            + dono.get().getNome() + "; vínculo não restaurado."));
                } else {
                    codigoParaVincular = codigoCarteirinha;
                }
            }

            if (aluno == null) {
                Aluno novo = new Aluno(matricula, nome, cpf, turma);
                novo.setCodigoCarteirinha(codigoParaVincular);
                alunoRepository.save(novo);
                inseridos++;
            } else if (aluno.getMatricula().equals(matricula)
                    && aluno.getNome().equals(nome)
                    && aluno.getCpf().equals(cpf)
                    && aluno.getTurma().getId().equals(turma.getId())
                    && (codigoParaVincular == null || codigoParaVincular.equals(aluno.getCodigoCarteirinha()))) {
                semAlteracao++;
            } else {
                aluno.setMatricula(matricula);
                aluno.setNome(nome);
                aluno.setCpf(cpf);
                aluno.setTurma(turma);
                if (codigoParaVincular != null) aluno.setCodigoCarteirinha(codigoParaVincular);
                alunoRepository.save(aluno);
                atualizados++;
            }
        }

        int[] registros = planilha.registros() == null ? new int[]{0, 0} : importarRegistros(planilha.registros(), erros);

        Map<String, Object> resumo = new LinkedHashMap<>();
        resumo.put("status", "sucesso");
        resumo.put("linhasLidas", linhasLidas);
        resumo.put("inseridos", inseridos);
        resumo.put("atualizados", atualizados);
        resumo.put("semAlteracao", semAlteracao);
        resumo.put("turmasCriadas", turmasCriadas);
        resumo.put("registrosInseridos", registros[0]);
        resumo.put("registrosExistentes", registros[1]);
        resumo.put("erros", erros);
        return resumo;
    }

    /**
     * Lê a planilha Excel: aba "Alunos" (ou a primeira) e aba "Registros", se houver.
     * Arquivo protegido: tenta a senha informada e, sem ela, a senha dos backups.
     */
    private Planilha lerExcel(byte[] bytes, String senhaInformada) throws IOException {
        String senhaBackup = config.senhaArquivo();
        String senha = senhaInformada != null && !senhaInformada.isBlank() ? senhaInformada
                : (senhaBackup != null && !senhaBackup.isBlank() ? senhaBackup : null);
        Workbook workbook;
        try {
            workbook = WorkbookFactory.create(new ByteArrayInputStream(bytes), senha);
        } catch (EncryptedDocumentException e) {
            throw new IllegalArgumentException(senha == null
                    ? "A planilha está protegida por senha. Informe a senha do arquivo."
                    : "Senha da planilha incorreta.");
        }
        try (workbook) {
            if (workbook.getNumberOfSheets() == 0) {
                return new Planilha(new ArrayList<>(), null);
            }
            DataFormatter formatter = new DataFormatter(new Locale("pt", "BR"));
            FormulaEvaluator evaluator = workbook.getCreationHelper().createFormulaEvaluator();
            Sheet abaAlunos = Optional.ofNullable(workbook.getSheet(PlanilhaBackupService.ABA_ALUNOS))
                    .orElse(workbook.getSheetAt(0));
            Sheet abaRegistros = workbook.getSheet(PlanilhaBackupService.ABA_REGISTROS);
            return new Planilha(lerAba(abaAlunos, formatter, evaluator),
                    abaRegistros == null ? null : lerAba(abaRegistros, formatter, evaluator));
        }
    }

    private List<List<String>> lerAba(Sheet sheet, DataFormatter formatter, FormulaEvaluator evaluator) {
        List<List<String>> linhas = new ArrayList<>();
        int ultimaLinha = sheet.getLastRowNum();
        for (int r = 0; r <= ultimaLinha; r++) {
            Row row = sheet.getRow(r);
            if (row == null) {
                linhas.add(Collections.emptyList());
                continue;
            }
            int ultimaColuna = row.getLastCellNum();
            List<String> valores = new ArrayList<>();
            for (int c = 0; c < ultimaColuna; c++) {
                valores.add(extrairTextoCelula(row.getCell(c), formatter, evaluator));
            }
            linhas.add(valores);
        }
        return linhas;
    }

    /**
     * Aba "Registros" do backup: insere os registros que ainda não existem
     * (mesmo aluno, data, horário e tipo). Devolve {inseridos, já existentes}.
     */
    private int[] importarRegistros(List<List<String>> linhas, List<Map<String, Object>> erros) {
        if (linhas.isEmpty()) return new int[]{0, 0};
        Map<String, Integer> indices = mapearCabecalhoRegistros(linhas.get(0));
        if (!indices.keySet().containsAll(List.of("matricula", "data", "horario", "tipo"))) {
            erros.add(criarErro(1, "Aba Registros: colunas obrigatórias ausentes (Nº de Matrícula, Data, Horário, Tipo). Registros não importados."));
            return new int[]{0, 0};
        }

        int inseridos = 0;
        int existentes = 0;
        Map<String, Optional<Aluno>> cacheAlunos = new HashMap<>();
        for (int i = 1; i < linhas.size(); i++) {
            List<String> linha = linhas.get(i);
            int numeroLinha = i + 1;
            String matricula = valorColuna(linha, indices.get("matricula"));
            String dataTexto = valorColuna(linha, indices.get("data"));
            String horarioTexto = valorColuna(linha, indices.get("horario"));
            String tipoTexto = valorColuna(linha, indices.get("tipo"));
            if (matricula.isEmpty() && dataTexto.isEmpty() && horarioTexto.isEmpty() && tipoTexto.isEmpty()) continue;

            Optional<Aluno> aluno = cacheAlunos.computeIfAbsent(matricula, alunoRepository::findByMatricula);
            LocalDate data = parsearData(dataTexto);
            LocalTime horario = parsearHorario(horarioTexto);
            if (aluno.isEmpty()) {
                erros.add(criarErro(numeroLinha, "Aba Registros: nenhum aluno com a matrícula " + matricula + "."));
                continue;
            }
            if (data == null || horario == null) {
                erros.add(criarErro(numeroLinha, "Aba Registros: data ou horário inválido."));
                continue;
            }
            String tipo = tipoDoTexto(tipoTexto);
            if (registroRepository.existsByAlunoIdAndDataRegistroAndHorarioRegistroAndTipo(
                    aluno.get().getId(), data, horario, tipo)) {
                existentes++;
                continue;
            }
            RegistroAtraso registro = new RegistroAtraso();
            registro.setAluno(aluno.get());
            registro.setDataRegistro(data);
            registro.setHorarioRegistro(horario);
            registro.setTipo(tipo);
            registro.setOrigemRegistro(origemDoTexto(valorColuna(linha, indices.get("origem"))));
            registroRepository.save(registro);
            inseridos++;
        }
        return new int[]{inseridos, existentes};
    }

    private Map<String, Integer> mapearCabecalhoRegistros(List<String> cabecalho) {
        Map<String, Integer> indices = new HashMap<>();
        for (int i = 0; i < cabecalho.size(); i++) {
            switch (normalizarTexto(cabecalho.get(i))) {
                case "no de matricula", "n de matricula", "numero de matricula", "matricula" -> indices.putIfAbsent("matricula", i);
                case "nome", "aluno" -> indices.putIfAbsent("nome", i);
                case "data" -> indices.putIfAbsent("data", i);
                case "horario", "hora" -> indices.putIfAbsent("horario", i);
                case "tipo" -> indices.putIfAbsent("tipo", i);
                case "origem" -> indices.putIfAbsent("origem", i);
                default -> { }
            }
        }
        return indices;
    }

    private String tipoDoTexto(String texto) {
        String t = normalizarTexto(texto);
        return t.contains("saida") || t.contains("adiantad") ? "Saída Adiantada" : "Atraso";
    }

    private String origemDoTexto(String texto) {
        return "voz".equals(normalizarTexto(texto)) ? "Voz" : "Manual";
    }

    /**
     * Lê um arquivo de backup do sistema só para análise (painel): devolve os
     * alunos (sem CPF) e os registros da planilha, sem gravar nada no banco.
     * Arquivo protegido: senha informada ou, sem ela, a senha dos backups.
     */
    public Map<String, Object> lerParaAnalise(MultipartFile arquivo, String senhaArquivo) throws IOException {
        if (arquivo == null || arquivo.isEmpty()) {
            throw new IllegalArgumentException("Nenhum arquivo foi enviado.");
        }
        String nomeArquivo = Optional.ofNullable(arquivo.getOriginalFilename()).orElse("");
        if (nomeArquivo.toLowerCase(Locale.ROOT).endsWith(".csv")) {
            throw new IllegalArgumentException("Use a planilha de backup do sistema (.xlsx), que tem a aba Registros.");
        }
        Planilha planilha = lerExcel(arquivo.getBytes(), senhaArquivo);
        if (planilha.registros() == null || planilha.registros().isEmpty()) {
            throw new IllegalArgumentException("A planilha não tem a aba Registros. Use um arquivo gerado em Backup.");
        }
        Map<String, Integer> indicesRegistros = mapearCabecalhoRegistros(planilha.registros().get(0));
        if (!indicesRegistros.keySet().containsAll(List.of("matricula", "data", "horario", "tipo"))) {
            throw new IllegalArgumentException("Aba Registros sem as colunas Nº de Matrícula, Data, Horário e Tipo.");
        }

        // Alunos da planilha, pela matrícula (o CPF não sai daqui).
        Map<String, Map<String, Object>> alunos = new LinkedHashMap<>();
        List<List<String>> linhasAlunos = planilha.alunos();
        if (!linhasAlunos.isEmpty()) {
            Map<String, Integer> indices = mapearCabecalho(linhasAlunos.get(0));
            for (int i = 1; i < linhasAlunos.size(); i++) {
                List<String> linha = linhasAlunos.get(i);
                String matricula = valorColuna(linha, indices.get("matricula"));
                if (matricula.isEmpty() || alunos.containsKey(matricula)) continue;
                Map<String, Object> aluno = new LinkedHashMap<>();
                aluno.put("matricula", matricula);
                aluno.put("nome", valorColuna(linha, indices.get("nome")));
                aluno.put("turma", valorColuna(linha, indices.get("turma")));
                aluno.put("curso", valorColuna(linha, indices.get("curso")));
                aluno.put("tipoCurso", valorColuna(linha, indices.get("tipoCurso")));
                alunos.put(matricula, aluno);
            }
        }

        List<Map<String, Object>> registros = new ArrayList<>();
        int ignorados = 0;
        List<List<String>> linhas = planilha.registros();
        for (int i = 1; i < linhas.size(); i++) {
            List<String> linha = linhas.get(i);
            String matricula = valorColuna(linha, indicesRegistros.get("matricula"));
            String dataTexto = valorColuna(linha, indicesRegistros.get("data"));
            String horarioTexto = valorColuna(linha, indicesRegistros.get("horario"));
            if (matricula.isEmpty() && dataTexto.isEmpty() && horarioTexto.isEmpty()) continue;
            LocalDate data = parsearData(dataTexto);
            LocalTime horario = parsearHorario(horarioTexto);
            if (matricula.isEmpty() || data == null || horario == null) {
                ignorados++;
                continue;
            }
            Map<String, Object> aluno = alunos.get(matricula);
            Map<String, Object> registro = new LinkedHashMap<>();
            registro.put("matricula", matricula);
            registro.put("nome", aluno != null ? aluno.get("nome") : valorColuna(linha, indicesRegistros.get("nome")));
            registro.put("turma", aluno != null ? aluno.get("turma") : "");
            registro.put("curso", aluno != null ? aluno.get("curso") : "");
            registro.put("tipoCurso", aluno != null ? aluno.get("tipoCurso") : "");
            registro.put("tipo", tipoDoTexto(valorColuna(linha, indicesRegistros.get("tipo"))));
            registro.put("data", data.toString());
            registro.put("horario", horario.format(DateTimeFormatter.ofPattern("HH:mm")));
            registro.put("origemRegistro", origemDoTexto(valorColuna(linha, indicesRegistros.get("origem"))));
            registros.add(registro);
        }

        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("arquivo", nomeArquivo);
        resposta.put("alunos", new ArrayList<>(alunos.values()));
        resposta.put("registros", registros);
        resposta.put("linhasIgnoradas", ignorados);
        return resposta;
    }

    private static LocalDate parsearData(String texto) {
        for (String formato : List.of("yyyy-MM-dd", "dd/MM/yyyy", "d/M/yyyy", "dd/MM/yy", "d/M/yy")) {
            try {
                return LocalDate.parse(texto.trim(), DateTimeFormatter.ofPattern(formato));
            } catch (DateTimeParseException ignorado) {
                // tenta o próximo formato
            }
        }
        return null;
    }

    private static LocalTime parsearHorario(String texto) {
        for (String formato : List.of("HH:mm", "H:mm", "HH:mm:ss", "H:mm:ss")) {
            try {
                return LocalTime.parse(texto.trim(), DateTimeFormatter.ofPattern(formato)).withSecond(0);
            } catch (DateTimeParseException ignorado) {
                // tenta o próximo formato
            }
        }
        return null;
    }

    private String extrairTextoCelula(Cell cell, DataFormatter formatter, FormulaEvaluator evaluator) {
        if (cell == null) {
            return "";
        }
        if (cell.getCellType() == CellType.NUMERIC && !DateUtil.isCellDateFormatted(cell)) {
            String formatado = formatter.formatCellValue(cell, evaluator).trim();
            if (!formatado.isEmpty() && !formatado.contains("E") && !formatado.contains("e")
                    && !formatado.contains(",") && !formatado.contains(".")) {
                return formatado;
            }
            BigDecimal bd = BigDecimal.valueOf(cell.getNumericCellValue()).stripTrailingZeros();
            return bd.toPlainString();
        }
        return formatter.formatCellValue(cell, evaluator).trim();
    }

    private List<List<String>> lerCsv(InputStream inputStream) throws IOException {
        List<List<String>> linhas = new ArrayList<>();
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(inputStream, StandardCharsets.UTF_8))) {
            String linha;
            Character separador = null;
            while ((linha = reader.readLine()) != null) {
                if (linhas.isEmpty() && linha.startsWith("\uFEFF")) {
                    linha = linha.substring(1);
                }
                if (separador == null) {
                    separador = detectarSeparadorCsv(linha);
                }
                linhas.add(parsearLinhaCsv(linha, separador));
            }
        }
        return linhas;
    }

    private char detectarSeparadorCsv(String cabecalho) {
        int pontoVirgula = cabecalho.split(";", -1).length;
        int virgula = cabecalho.split(",", -1).length;
        return pontoVirgula > virgula ? ';' : ',';
    }

    private List<String> parsearLinhaCsv(String linha, char separador) {
        List<String> colunas = new ArrayList<>();
        StringBuilder atual = new StringBuilder();
        boolean entreAspas = false;

        for (int i = 0; i < linha.length(); i++) {
            char ch = linha.charAt(i);
            if (ch == '"') {
                if (entreAspas && i + 1 < linha.length() && linha.charAt(i + 1) == '"') {
                    atual.append('"');
                    i++;
                } else {
                    entreAspas = !entreAspas;
                }
            } else if (ch == separador && !entreAspas) {
                colunas.add(atual.toString().trim());
                atual.setLength(0);
            } else {
                atual.append(ch);
            }
        }
        colunas.add(atual.toString().trim());
        return colunas;
    }

    private Map<String, Integer> mapearCabecalho(List<String> cabecalho) {
        Map<String, Integer> indices = new HashMap<>();
        for (int i = 0; i < cabecalho.size(); i++) {
            String normalizado = normalizarTexto(cabecalho.get(i));
            switch (normalizado) {
                case "no de matricula", "n de matricula", "numero de matricula", "matricula" ->
                        indices.putIfAbsent("matricula", i);
                case "nome", "nome completo", "aluno" ->
                        indices.putIfAbsent("nome", i);
                case "cpf" ->
                        indices.putIfAbsent("cpf", i);
                case "tipo de curso", "tipodecurso" ->
                        indices.putIfAbsent("tipoCurso", i);
                case "curso" ->
                        indices.putIfAbsent("curso", i);
                case "turma", "codigo da turma", "codigo turma" ->
                        indices.putIfAbsent("turma", i);
                case "codigo da carteirinha", "codigo carteirinha", "carteirinha" ->
                        indices.putIfAbsent("carteirinha", i);
                default -> {
                    // Colunas extras ignoradas
                }
            }
        }
        return indices;
    }

    private void validarColunasObrigatorias(Map<String, Integer> indices) {
        List<String> faltantes = new ArrayList<>();
        if (!indices.containsKey("matricula")) faltantes.add("Nº de Matrícula");
        if (!indices.containsKey("nome")) faltantes.add("Nome");
        if (!indices.containsKey("cpf")) faltantes.add("CPF");
        if (!indices.containsKey("tipoCurso")) faltantes.add("Tipo de Curso");
        if (!indices.containsKey("curso")) faltantes.add("Curso");
        if (!indices.containsKey("turma")) faltantes.add("Turma");

        if (!faltantes.isEmpty()) {
            throw new IllegalArgumentException("Colunas obrigatórias ausentes na planilha: " + String.join(", ", faltantes));
        }
    }

    private String validarLinha(String matricula, String nome, String cpf, String tipoCurso, String curso, String codigoTurma) {
        if (matricula.isEmpty()) return "Nº de Matrícula vazio.";
        if (nome.isEmpty()) return "Nome vazio.";
        if (cpf.length() != 11) return "CPF inválido (deve conter 11 dígitos).";
        if (tipoCurso.isEmpty()) return "Tipo de Curso vazio.";
        if (curso.isEmpty()) return "Curso vazio.";
        if (codigoTurma.isEmpty()) return "Turma vazia.";
        return null;
    }

    private String normalizarCpf(String cpfRaw) {
        String digits = cpfRaw.replaceAll("\\D", "");
        // Planilhas numéricas do Excel/Sheets removem zeros à esquerda de CPFs iniciados em 0.
        if (digits.length() >= 8 && digits.length() < 11) {
            return String.format("%11s", digits).replace(' ', '0');
        }
        return digits;
    }

    private String valorColuna(List<String> linha, Integer indice) {
        if (indice == null || indice < 0 || indice >= linha.size()) {
            return "";
        }
        return Optional.ofNullable(linha.get(indice)).orElse("").trim();
    }

    private String normalizarTexto(String texto) {
        if (texto == null) return "";
        String semAcento = Normalizer.normalize(texto, Normalizer.Form.NFD)
                .replaceAll("\\p{M}", "");
        return semAcento
                .replace("º", "o")
                .replace("°", "o")
                .replaceAll("[^a-zA-Z0-9 ]", " ")
                .replaceAll("\\s+", " ")
                .trim()
                .toLowerCase(Locale.ROOT);
    }

    private Map<String, Object> criarErro(int linha, String motivo) {
        Map<String, Object> erro = new LinkedHashMap<>();
        erro.put("linha", linha);
        erro.put("motivo", motivo);
        return erro;
    }
}
