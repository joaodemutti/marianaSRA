package com.senai.mariana.controllers;

import com.senai.mariana.models.Aluno;
import com.senai.mariana.repositories.AlunoRepository;
import com.senai.mariana.services.TokenPontoService;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;

/**
 * Identificação do aluno pela carteirinha.
 *
 * O QR Code da carteirinha traz um código do emissor, sem relação com CPF ou
 * matrícula. Por isso ele é vinculado ao aluno na primeira leitura: se o código
 * não for encontrado, a tela lê o código de barras da carteirinha (que traz o
 * CPF) e chama {@code /vincular}.
 *
 * Estes endpoints são públicos (usados pela tela de ponto), então devolvem o
 * mínimo: só o nome do aluno e um token de ponto de uso único, exigido para
 * registrar. Nada de CPF, matrícula ou turma: o código do QR é sequencial e
 * permitiria levantar dados de outros alunos.
 */
@RestController
@RequestMapping("/api/carteirinha")
@CrossOrigin(origins = "*")
public class CarteirinhaController {

    private static final int TAMANHO_MAXIMO_CODIGO = 64;

    private final AlunoRepository alunoRepository;
    private final TokenPontoService tokenPontoService;

    public CarteirinhaController(AlunoRepository alunoRepository, TokenPontoService tokenPontoService) {
        this.alunoRepository = alunoRepository;
        this.tokenPontoService = tokenPontoService;
    }

    /** Busca o aluno vinculado ao código lido do QR Code. */
    @GetMapping
    public ResponseEntity<Map<String, Object>> buscar(@RequestParam(value = "codigo", required = false) String codigo) {
        String codigoNormalizado = normalizarCodigo(codigo);
        if (codigoNormalizado == null) {
            return responder(HttpStatus.BAD_REQUEST, "codigo_invalido", "Código da carteirinha inválido.", null);
        }
        return alunoRepository.findByCodigoCarteirinha(codigoNormalizado)
                .map(aluno -> responder(HttpStatus.OK, "encontrado", "Aluno encontrado: " + aluno.getNome() + ".", aluno))
                .orElseGet(() -> responder(HttpStatus.NOT_FOUND, "nao_encontrado",
                        "Carteirinha não cadastrada.", null));
    }

    /**
     * Identifica o aluno só pelo CPF do código de barras, sem vincular o QR.
     * POST para o CPF não ficar em URL nem em logs de acesso.
     */
    @PostMapping("/cpf")
    public ResponseEntity<Map<String, Object>> buscarPorCpf(@RequestBody(required = false) Map<String, String> dados) {
        String cpf = normalizarCpf(dados == null ? null : dados.get("cpf"));
        if (cpf == null) {
            return responder(HttpStatus.BAD_REQUEST, "cpf_invalido",
                    "O código de barras lido não é um CPF válido.", null);
        }
        return alunoRepository.findByCpf(cpf)
                .map(aluno -> responder(HttpStatus.OK, "encontrado", "Aluno encontrado: " + aluno.getNome() + ".", aluno))
                .orElseGet(() -> responder(HttpStatus.NOT_FOUND, "aluno_nao_encontrado",
                        "Nenhum aluno encontrado com o CPF da carteirinha. Verifique se a planilha de alunos foi importada.",
                        null));
    }

    /** Vincula o código do QR Code ao aluno do CPF lido no código de barras. */
    @PostMapping("/vincular")
    @Transactional
    public ResponseEntity<Map<String, Object>> vincular(@RequestBody(required = false) Map<String, String> dados) {
        String codigo = normalizarCodigo(dados == null ? null : dados.get("codigo"));
        if (codigo == null) {
            return responder(HttpStatus.BAD_REQUEST, "codigo_invalido", "Código da carteirinha inválido.", null);
        }
        String cpf = normalizarCpf(dados.get("cpf"));
        if (cpf == null) {
            return responder(HttpStatus.BAD_REQUEST, "cpf_invalido",
                    "O código de barras lido não é um CPF válido.", null);
        }

        Optional<Aluno> encontrado = alunoRepository.findByCpf(cpf);
        if (encontrado.isEmpty()) {
            return responder(HttpStatus.NOT_FOUND, "aluno_nao_encontrado",
                    "Nenhum aluno encontrado com o CPF da carteirinha. Verifique se a planilha de alunos foi importada.",
                    null);
        }
        Aluno aluno = encontrado.get();

        Optional<Aluno> donoDoCodigo = alunoRepository.findByCodigoCarteirinha(codigo);
        if (donoDoCodigo.isPresent() && !donoDoCodigo.get().getId().equals(aluno.getId())) {
            return responder(HttpStatus.CONFLICT, "codigo_em_uso",
                    "Esta carteirinha já está vinculada a outro aluno.", null);
        }

        // Um código diferente já vinculado é substituído (ex.: carteirinha nova).
        aluno.setCodigoCarteirinha(codigo);
        alunoRepository.save(aluno);
        return responder(HttpStatus.OK, "vinculado",
                "Carteirinha vinculada. Aluno encontrado: " + aluno.getNome() + ".", aluno);
    }

    private ResponseEntity<Map<String, Object>> responder(HttpStatus status, String situacao, String mensagem, Aluno aluno) {
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("status", situacao);
        corpo.put("mensagem", mensagem);
        if (aluno != null) {
            corpo.put("aluno", Map.of("nome", aluno.getNome()));
            corpo.put("tokenPonto", tokenPontoService.emitir(aluno.getId()));
        }
        return ResponseEntity.status(status).body(corpo);
    }

    private String normalizarCodigo(String codigo) {
        if (codigo == null) return null;
        String limpo = codigo.trim();
        if (limpo.isEmpty() || limpo.length() > TAMANHO_MAXIMO_CODIGO) return null;
        return limpo;
    }

    /**
     * Extrai o CPF do código de barras. Simbologias como ITF exigem quantidade
     * par de dígitos e podem trazer zeros extras à esquerda; CPFs que começam
     * com zero podem vir sem ele.
     */
    static String normalizarCpf(String valor) {
        if (valor == null || !valor.matches("[\\d.\\-\\s]+")) return null;
        String digitos = valor.replaceAll("\\D", "").replaceFirst("^0+", "");
        if (digitos.isEmpty() || digitos.length() > 11 || digitos.length() < 8) return null;
        return "0".repeat(11 - digitos.length()) + digitos;
    }
}
