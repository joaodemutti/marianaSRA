package com.senai.mariana.controllers;

import com.senai.mariana.auth.AutenticacaoService;
import com.senai.mariana.auth.ClienteHttp;
import com.senai.mariana.auth.LimiteTentativas;
import com.senai.mariana.models.Aluno;
import com.senai.mariana.repositories.AlunoRepository;
import com.senai.mariana.services.TokenPontoService;
import jakarta.servlet.http.HttpServletRequest;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.bind.annotation.*;

import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.function.Supplier;

/**
 * Identificação do aluno pela carteirinha.
 *
 * O QR Code da carteirinha traz um código do emissor, sem relação com CPF ou
 * matrícula. Por isso ele é vinculado ao aluno na primeira leitura: se o código
 * não for encontrado, a tela lê o código de barras da carteirinha (que traz o
 * CPF) e chama {@code /vincular}.
 *
 * Estes endpoints são públicos (usados pela tela de ponto), então devolvem o
 * mínimo: só o nome do aluno. O token de ponto (uso único, exigido para
 * registrar) vai num cookie HttpOnly, fora do alcance do JavaScript. Nada de
 * CPF, matrícula ou turma.
 *
 * Proteções contra quem tenta adivinhar códigos (o do QR é sequencial):
 * leituras sem sucesso são limitadas por IP, e o vínculo público só vale para
 * aluno sem carteirinha (trocar o vínculo é tarefa da administração).
 */
@RestController
@RequestMapping("/api/carteirinha")
@CrossOrigin(origins = "*")
public class CarteirinhaController {

    private static final int TAMANHO_MAXIMO_CODIGO = 64;
    private static final String CHAVE_INTERNA_ALUNO = "_alunoId";
    /** Generoso para a fila da entrada (vários alunos atrás do mesmo IP da escola). */
    static final int MAXIMO_FALHAS_POR_IP = 30;
    static final Duration JANELA_FALHAS = Duration.ofMinutes(10);

    private final AlunoRepository alunoRepository;
    private final TokenPontoService tokenPontoService;
    private final AutenticacaoService autenticacao;
    private final LimiteTentativas falhasPorIp = new LimiteTentativas(MAXIMO_FALHAS_POR_IP, JANELA_FALHAS, Clock.systemUTC());

    public CarteirinhaController(AlunoRepository alunoRepository, TokenPontoService tokenPontoService,
                                 AutenticacaoService autenticacao) {
        this.alunoRepository = alunoRepository;
        this.tokenPontoService = tokenPontoService;
        this.autenticacao = autenticacao;
    }

    /** Busca o aluno vinculado ao código lido do QR Code. */
    @GetMapping
    public ResponseEntity<Map<String, Object>> buscar(@RequestParam(value = "codigo", required = false) String codigo,
                                                      HttpServletRequest req) {
        return comLimite(req, () -> {
            String codigoNormalizado = normalizarCodigo(codigo);
            if (codigoNormalizado == null) {
                return responder(HttpStatus.BAD_REQUEST, "codigo_invalido", "Código da carteirinha inválido.", null);
            }
            return alunoRepository.findByCodigoCarteirinha(codigoNormalizado)
                    .map(aluno -> responder(HttpStatus.OK, "encontrado", "Aluno encontrado: " + aluno.getNome() + ".", aluno))
                    .orElseGet(() -> responder(HttpStatus.NOT_FOUND, "nao_encontrado",
                            "Carteirinha não cadastrada.", null));
        });
    }

    /**
     * Identifica o aluno só pelo CPF do código de barras, sem vincular o QR.
     * POST para o CPF não ficar em URL nem em logs de acesso.
     */
    @PostMapping("/cpf")
    public ResponseEntity<Map<String, Object>> buscarPorCpf(@RequestBody(required = false) Map<String, String> dados,
                                                            HttpServletRequest req) {
        return comLimite(req, () -> {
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
        });
    }

    /** Vincula o código do QR Code ao aluno do CPF lido no código de barras (só se ele não tiver carteirinha). */
    @PostMapping("/vincular")
    @Transactional
    public ResponseEntity<Map<String, Object>> vincular(@RequestBody(required = false) Map<String, String> dados,
                                                        HttpServletRequest req) {
        return comLimite(req, () -> {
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
                        "Esta carteirinha já está vinculada a outro aluno. Procure a administração.", null);
            }
            // Trocar uma carteirinha já vinculada só pela administração: quem soubesse
            // o CPF de um aluno poderia, senão, "sequestrar" o vínculo dele.
            if (aluno.getCodigoCarteirinha() != null && !aluno.getCodigoCarteirinha().equals(codigo)) {
                return responder(HttpStatus.CONFLICT, "aluno_ja_vinculado",
                        "Este aluno já tem outra carteirinha vinculada. Procure a administração.", null);
            }

            aluno.setCodigoCarteirinha(codigo);
            alunoRepository.save(aluno);
            return responder(HttpStatus.OK, "vinculado",
                    "Carteirinha vinculada. Aluno encontrado: " + aluno.getNome() + ".", aluno);
        });
    }

    /**
     * Vínculo pela administração, na própria tela de ponto, quando o código de
     * barras não é lido: o QR lido + o CPF digitado + um código do app
     * autenticador (de uso único, sem abrir sessão de login). Por ser
     * autorizado pela administração, pode trocar a carteirinha antiga do aluno.
     */
    @PostMapping("/vincular-manual")
    @Transactional
    public ResponseEntity<Map<String, Object>> vincularManual(@RequestBody(required = false) Map<String, String> dados,
                                                              HttpServletRequest req) {
        return comLimite(req, () -> {
            String codigo = normalizarCodigo(dados == null ? null : dados.get("codigo"));
            if (codigo == null) {
                return responder(HttpStatus.BAD_REQUEST, "codigo_invalido", "Código da carteirinha inválido.", null);
            }
            String digitado = dados.get("cpf");
            String cpf = digitado != null && digitado.replaceAll("\\D", "").length() == 11 ? normalizarCpf(digitado) : null;
            if (cpf == null) {
                return responder(HttpStatus.BAD_REQUEST, "cpf_invalido", "Digite os 11 números do CPF.", null);
            }

            // O código do autenticador vem antes de qualquer consulta: sem ele não
            // se descobre nem se um CPF está cadastrado.
            AutenticacaoService.Resultado autorizacao = autenticacao.autorizar(dados.get("codigoAutenticador"), ClienteHttp.ip(req));
            switch (autorizacao.situacao()) {
                case OK -> { }
                case BLOQUEADO -> {
                    ResponseEntity<Map<String, Object>> r = responder(HttpStatus.TOO_MANY_REQUESTS, "muitas_tentativas",
                            "Muitos códigos errados. Aguarde " + minutos(autorizacao.esperarSegundos()) + " e tente de novo.", null);
                    return ResponseEntity.status(r.getStatusCode())
                            .header(HttpHeaders.RETRY_AFTER, String.valueOf(autorizacao.esperarSegundos()))
                            .body(r.getBody());
                }
                case NAO_CONFIGURADO, SEM_AUTENTICADOR -> {
                    return responder(HttpStatus.SERVICE_UNAVAILABLE, "sem_autenticador",
                            "Nenhum app autenticador cadastrado. Cadastre um na área de administração.", null);
                }
                default -> {
                    return responder(HttpStatus.FORBIDDEN, "codigo_autenticador_invalido",
                            "Código do autenticador inválido ou já usado. Use o código atual do app.", null);
                }
            }

            Optional<Aluno> encontrado = alunoRepository.findByCpf(cpf);
            if (encontrado.isEmpty()) {
                return responder(HttpStatus.NOT_FOUND, "aluno_nao_encontrado",
                        "Nenhum aluno com este CPF. Confira os números ou importe a planilha de alunos.", null);
            }
            Aluno aluno = encontrado.get();
            Optional<Aluno> donoDoCodigo = alunoRepository.findByCodigoCarteirinha(codigo);
            if (donoDoCodigo.isPresent() && !donoDoCodigo.get().getId().equals(aluno.getId())) {
                return responder(HttpStatus.CONFLICT, "codigo_em_uso",
                        "Esta carteirinha já está vinculada a outro aluno. Desvincule-a em Importar Alunos.", null);
            }
            aluno.setCodigoCarteirinha(codigo);
            alunoRepository.save(aluno);
            return responder(HttpStatus.OK, "vinculado",
                    "Carteirinha vinculada. Aluno encontrado: " + aluno.getNome() + ".", aluno);
        });
    }

    private static String minutos(long segundos) {
        long m = Math.max(1, (segundos + 59) / 60);
        return m == 1 ? "1 minuto" : m + " minutos";
    }

    /** Recusa IPs com muitas leituras sem sucesso e conta as novas falhas. */
    private ResponseEntity<Map<String, Object>> comLimite(HttpServletRequest req,
                                                          Supplier<ResponseEntity<Map<String, Object>>> acao) {
        String ip = ClienteHttp.ip(req);
        long espera = falhasPorIp.segundosBloqueado(ip);
        if (espera > 0) {
            ResponseEntity<Map<String, Object>> bloqueio = responder(HttpStatus.TOO_MANY_REQUESTS, "muitas_tentativas",
                    "Muitas leituras não reconhecidas. Aguarde alguns minutos ou procure a administração.", null);
            return ResponseEntity.status(bloqueio.getStatusCode())
                    .header(HttpHeaders.RETRY_AFTER, String.valueOf(espera))
                    .body(bloqueio.getBody());
        }
        ResponseEntity<Map<String, Object>> resposta = acao.get();
        if (!resposta.getStatusCode().is2xxSuccessful()) {
            falhasPorIp.registrarFalha(ip);
            return resposta;
        }
        // Aluno identificado: o token de ponto vai num cookie HttpOnly, não no JSON.
        Map<String, Object> corpo = resposta.getBody();
        Object alunoId = corpo == null ? null : corpo.remove(CHAVE_INTERNA_ALUNO);
        if (!(alunoId instanceof Integer id)) return resposta;
        String token = tokenPontoService.emitir(id);
        return ResponseEntity.status(resposta.getStatusCode())
                .header(HttpHeaders.SET_COOKIE, TokenPontoService.cookie(token, ClienteHttp.https(req)).toString())
                .header(HttpHeaders.CACHE_CONTROL, "no-store")
                .body(corpo);
    }

    private ResponseEntity<Map<String, Object>> responder(HttpStatus status, String situacao, String mensagem, Aluno aluno) {
        Map<String, Object> corpo = new LinkedHashMap<>();
        corpo.put("status", situacao);
        corpo.put("mensagem", mensagem);
        if (aluno != null) {
            corpo.put("aluno", Map.of("nome", aluno.getNome()));
            corpo.put(CHAVE_INTERNA_ALUNO, aluno.getId()); // tirado em comLimite, vira o cookie do token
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
