package com.senai.mariana.controllers;

import com.senai.mariana.auth.ClienteHttp;
import com.senai.mariana.models.Aluno;
import com.senai.mariana.models.RegistroAtraso;
import com.senai.mariana.repositories.AlunoRepository;
import com.senai.mariana.repositories.RegistroAtrasoRepository;
import com.senai.mariana.services.TokenPontoService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.*;

@RestController
@RequestMapping("/api/frequencia")
public class PresencaController {

    private static final DateTimeFormatter FORMATO_HORA = DateTimeFormatter.ofPattern("HH:mm");
    /** Horário da escola, independente do fuso do servidor (o Render roda em UTC). */
    static final ZoneId FUSO_ESCOLA = ZoneId.of("America/Sao_Paulo");

    private final AlunoRepository alunoRepository;
    private final RegistroAtrasoRepository registroAtrasoRepository;
    private final TokenPontoService tokenPontoService;
    private final Clock clock;

    public PresencaController(
            AlunoRepository alunoRepository,
            RegistroAtrasoRepository registroAtrasoRepository,
            TokenPontoService tokenPontoService
    ) {
        this.alunoRepository = alunoRepository;
        this.registroAtrasoRepository = registroAtrasoRepository;
        this.tokenPontoService = tokenPontoService;
        this.clock = Clock.system(FUSO_ESCOLA);
    }

    /** Lista os registros (usada pelo relatório). */
    @GetMapping("/registrar")
    public ResponseEntity<List<Map<String, Object>>> listarFrequencias() {
        List<Map<String, Object>> registros = registroAtrasoRepository.findAllWithAlunoAndTurma().stream()
                .map(this::mapearRegistro)
                .toList();
        return ResponseEntity.ok(registros);
    }

    /**
     * Registra o ponto do aluno identificado pela carteirinha. Exige o token de
     * ponto do cookie HttpOnly criado na identificação (uso único, válido por
     * poucos minutos); o cookie é apagado na resposta. Data e horário são os
     * do servidor, no fuso da escola.
     */
    @PostMapping("/ponto")
    public ResponseEntity<Map<String, Object>> registrarPonto(@RequestBody(required = false) Map<String, String> dados,
                                                              HttpServletRequest req) {
        String token = ClienteHttp.cookie(req, TokenPontoService.COOKIE);
        String apagarCookie = TokenPontoService.cookie(null, ClienteHttp.https(req)).toString();
        Optional<Aluno> aluno = tokenPontoService.consumir(token).flatMap(alunoRepository::findById);
        if (aluno.isEmpty()) {
            ResponseEntity<Map<String, Object>> erro = responderErro(HttpStatus.UNAUTHORIZED,
                    "Identificação expirada ou inválida. Leia a carteirinha novamente.");
            return ResponseEntity.status(erro.getStatusCode()).header(HttpHeaders.SET_COOKIE, apagarCookie).body(erro.getBody());
        }

        LocalDateTime agora = LocalDateTime.now(clock);
        RegistroAtraso registro = new RegistroAtraso();
        registro.setAluno(aluno.get());
        registro.setTipo(normalizarTipo(dados == null ? null : dados.get("tipo")));
        registro.setDataRegistro(agora.toLocalDate());
        registro.setHorarioRegistro(agora.toLocalTime().withSecond(0).withNano(0));
        registro.setOrigemRegistro(normalizarOrigem(dados == null ? null : dados.get("origemRegistro")));
        RegistroAtraso salvo = registroAtrasoRepository.save(registro);

        // Resposta pública: só o necessário para confirmar na tela.
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("status", "sucesso");
        resposta.put("nome", aluno.get().getNome());
        resposta.put("tipo", salvo.getTipo());
        resposta.put("data", salvo.getDataRegistro().toString());
        resposta.put("horario", salvo.getHorarioRegistro().format(FORMATO_HORA));
        resposta.put("mensagemVoz", salvo.getTipo() + " registrado com sucesso para " + aluno.get().getNome()
                + " às " + salvo.getHorarioRegistro().format(FORMATO_HORA) + ".");
        return ResponseEntity.ok().header(HttpHeaders.SET_COOKIE, apagarCookie).body(resposta);
    }

    private Map<String, Object> mapearRegistro(RegistroAtraso registro) {
        Aluno aluno = registro.getAluno();
        Map<String, Object> item = new LinkedHashMap<>();
        item.put("id", registro.getId());
        item.put("alunoId", aluno.getId());
        item.put("matricula", aluno.getMatricula());
        item.put("nome", aluno.getNome());
        item.put("turma", aluno.getTurma().getCodigoTurma());
        item.put("curso", aluno.getTurma().getCurso());
        item.put("tipoCurso", aluno.getTurma().getTipoCurso());
        item.put("tipo", registro.getTipo());
        item.put("data", registro.getDataRegistro().toString());
        item.put("horario", registro.getHorarioRegistro().format(FORMATO_HORA));
        item.put("origemRegistro", registro.getOrigemRegistro());
        return item;
    }

    private ResponseEntity<Map<String, Object>> responderErro(HttpStatus status, String mensagemVoz) {
        Map<String, Object> resposta = new LinkedHashMap<>();
        resposta.put("status", "erro");
        resposta.put("mensagemVoz", mensagemVoz);
        return ResponseEntity.status(status).body(resposta);
    }

    private String normalizarTipo(String tipo) {
        if (tipo != null) {
            String t = tipo.toLowerCase(Locale.ROOT);
            if (t.contains("adiantad") || t.contains("saída") || t.contains("saida")) {
                return "Saída Adiantada";
            }
        }
        return "Atraso";
    }

    private String normalizarOrigem(String origem) {
        if (origem != null && origem.trim().equalsIgnoreCase("voz")) {
            return "Voz";
        }
        return "Manual";
    }
}
