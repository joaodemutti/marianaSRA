package com.senai.mariana.services;

import com.senai.mariana.models.Aluno;
import com.senai.mariana.models.RegistroAtraso;
import com.senai.mariana.repositories.AlunoRepository;
import com.senai.mariana.repositories.RegistroAtrasoRepository;
import org.apache.poi.openxml4j.opc.OPCPackage;
import org.apache.poi.poifs.crypt.EncryptionInfo;
import org.apache.poi.poifs.crypt.EncryptionMode;
import org.apache.poi.poifs.crypt.Encryptor;
import org.apache.poi.poifs.filesystem.POIFSFileSystem;
import org.apache.poi.ss.usermodel.*;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.List;

/**
 * Gera a planilha de backup: o "dump" completo do sistema num .xlsx que o
 * importador aceita de volta (importar o mesmo arquivo não duplica nada).
 *
 * Abas:
 * - Alunos: mesmas colunas da importação + Código da Carteirinha;
 * - Registros: registros de ponto, ligados ao aluno pela matrícula;
 * - Sobre: data de geração e totais.
 *
 * Com senha, o arquivo sai criptografado no padrão do Excel (AES-256,
 * "Agile"): o Excel e o LibreOffice pedem a senha ao abrir.
 */
@Service
public class PlanilhaBackupService {

    public static final String ABA_ALUNOS = "Alunos";
    public static final String ABA_REGISTROS = "Registros";
    static final ZoneId FUSO = ZoneId.of("America/Sao_Paulo");
    private static final DateTimeFormatter HORA = DateTimeFormatter.ofPattern("HH:mm");

    /** Resultado da exportação, com o "retrato" do que entrou no arquivo. */
    public record Exportacao(byte[] arquivo, String nomeArquivo, int alunos, int registros,
                             Long maxRegistroId, Integer maxAlunoId, boolean criptografado) {
    }

    private final AlunoRepository alunoRepository;
    private final RegistroAtrasoRepository registroRepository;

    public PlanilhaBackupService(AlunoRepository alunoRepository, RegistroAtrasoRepository registroRepository) {
        this.alunoRepository = alunoRepository;
        this.registroRepository = registroRepository;
    }

    @Transactional(readOnly = true)
    public Exportacao exportar(String senha) throws IOException {
        List<Aluno> alunos = alunoRepository.findAllWithTurma();
        List<RegistroAtraso> registros = registroRepository.findAllWithAlunoAndTurma();
        LocalDateTime agora = LocalDateTime.now(FUSO);

        byte[] xlsx;
        try (XSSFWorkbook wb = new XSSFWorkbook(); ByteArrayOutputStream out = new ByteArrayOutputStream()) {
            CellStyle negrito = wb.createCellStyle();
            Font fonte = wb.createFont();
            fonte.setBold(true);
            negrito.setFont(fonte);
            CellStyle texto = wb.createCellStyle();
            texto.setDataFormat(wb.createDataFormat().getFormat("@"));

            Sheet abaAlunos = wb.createSheet(ABA_ALUNOS);
            cabecalho(abaAlunos, negrito, "Nº de Matrícula", "Nome", "CPF", "Tipo de Curso", "Curso", "Turma",
                    "Código da Carteirinha");
            int linha = 1;
            for (Aluno a : alunos) {
                linhaTexto(abaAlunos.createRow(linha++), texto, a.getMatricula(), a.getNome(), formatarCpf(a.getCpf()),
                        a.getTurma().getTipoCurso(), a.getTurma().getCurso(), a.getTurma().getCodigoTurma(),
                        a.getCodigoCarteirinha() == null ? "" : a.getCodigoCarteirinha());
            }
            larguras(abaAlunos, 18, 36, 18, 16, 30, 12, 26);

            Sheet abaRegistros = wb.createSheet(ABA_REGISTROS);
            cabecalho(abaRegistros, negrito, "Nº de Matrícula", "Nome", "Data", "Horário", "Tipo", "Origem");
            linha = 1;
            for (RegistroAtraso r : registros) {
                linhaTexto(abaRegistros.createRow(linha++), texto, r.getAluno().getMatricula(), r.getAluno().getNome(),
                        r.getDataRegistro().toString(), r.getHorarioRegistro().format(HORA), r.getTipo(),
                        r.getOrigemRegistro());
            }
            larguras(abaRegistros, 18, 36, 12, 10, 18, 10);

            Sheet sobre = wb.createSheet("Sobre");
            linhaTexto(sobre.createRow(0), negrito, "Backup do Registro de Atrasos");
            linhaTexto(sobre.createRow(1), texto, "Gerado em", agora.format(DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm")));
            linhaTexto(sobre.createRow(2), texto, "Alunos", String.valueOf(alunos.size()));
            linhaTexto(sobre.createRow(3), texto, "Registros", String.valueOf(registros.size()));
            linhaTexto(sobre.createRow(5), texto,
                    "Para restaurar: importe este arquivo na tela \"Importar Alunos\". Importar de novo não duplica nada.");
            larguras(sobre, 20, 40);

            wb.write(out);
            xlsx = out.toByteArray();
        }

        boolean criptografar = senha != null && !senha.isBlank();
        byte[] arquivo = criptografar ? criptografar(xlsx, senha) : xlsx;
        String nome = "backup-registro-atrasos-" + agora.format(DateTimeFormatter.ofPattern("yyyy-MM-dd-HHmm")) + ".xlsx";
        Long maxRegistro = registros.stream().map(RegistroAtraso::getId).max(Long::compare).orElse(null);
        Integer maxAluno = alunos.stream().map(Aluno::getId).max(Integer::compare).orElse(null);
        return new Exportacao(arquivo, nome, alunos.size(), registros.size(), maxRegistro, maxAluno, criptografar);
    }

    /** Criptografa um .xlsx com senha (padrão Agile do Excel, AES-256). */
    static byte[] criptografar(byte[] xlsx, String senha) throws IOException {
        try (POIFSFileSystem fs = new POIFSFileSystem(); ByteArrayOutputStream saida = new ByteArrayOutputStream()) {
            EncryptionInfo info = new EncryptionInfo(EncryptionMode.agile);
            Encryptor encryptor = info.getEncryptor();
            encryptor.confirmPassword(senha);
            try (OPCPackage pacote = OPCPackage.open(new ByteArrayInputStream(xlsx));
                 OutputStream os = encryptor.getDataStream(fs)) {
                pacote.save(os);
            } catch (Exception e) {
                throw new IOException("Falha ao criptografar a planilha.", e);
            }
            fs.writeFilesystem(saida);
            return saida.toByteArray();
        }
    }

    private static void cabecalho(Sheet aba, CellStyle estilo, String... titulos) {
        Row row = aba.createRow(0);
        for (int i = 0; i < titulos.length; i++) {
            Cell c = row.createCell(i);
            c.setCellValue(titulos[i]);
            c.setCellStyle(estilo);
        }
    }

    // Tudo como texto: matrícula/CPF não perdem zeros e datas não mudam de formato.
    private static void linhaTexto(Row row, CellStyle estilo, String... valores) {
        for (int i = 0; i < valores.length; i++) {
            Cell c = row.createCell(i);
            c.setCellStyle(estilo);
            c.setCellValue(valores[i]);
        }
    }

    private static void larguras(Sheet aba, int... caracteres) {
        for (int i = 0; i < caracteres.length; i++) aba.setColumnWidth(i, caracteres[i] * 256);
    }

    private static String formatarCpf(String cpf) {
        if (cpf == null || cpf.length() != 11) return cpf;
        return cpf.substring(0, 3) + "." + cpf.substring(3, 6) + "." + cpf.substring(6, 9) + "-" + cpf.substring(9);
    }
}
