/*
 * Tela de bater o ponto: identifica o aluno pela carteirinha.
 *
 * Botão "Ler QR Code":
 *   1. Lê o QR Code e busca o aluno vinculado a esse código.
 *   2. Se o código ainda não estiver vinculado, pede o código de barras da
 *      carteirinha (que traz o CPF) e vincula o QR ao aluno desse CPF.
 * Botão "Ler código de barras":
 *   Identifica o aluno só pelo CPF, sem vincular o QR.
 *
 * Encontrado o aluno, a API devolve só o nome (o token de ponto, de uso único,
 * vai num cookie HttpOnly que esta página não lê); a tela mostra o nome e segue
 * o fluxo normal (tipo de registro e envio), inclusive no modo de voz.
 *
 * O resultado de cada leitura (nome do aluno ou "não encontrado") é falado
 * sempre, com ou sem o modo de acessibilidade.
 *
 * Cada resultado é mostrado na tela e falado no modo de acessibilidade.
 */
(function () {
    'use strict';

    var modal = document.getElementById('modal-leitor');
    var titulo = document.getElementById('modal-leitor-titulo');
    var camera = document.getElementById('leitor-camera');
    var video = document.getElementById('leitor-video');
    var guia = document.getElementById('leitor-guia');
    var mensagem = document.getElementById('leitor-mensagem');
    var dica = document.getElementById('leitor-dica');
    var linkManual = document.getElementById('leitor-vincular-manual');
    var formManual = document.getElementById('leitor-manual');
    var campoCpf = document.getElementById('manual-cpf');
    var campoCodigo = document.getElementById('manual-codigo');
    var erroManual = document.getElementById('manual-erro');
    var botaoEnviarManual = document.getElementById('manual-enviar');
    var botaoVoltarManual = document.getElementById('manual-voltar');
    var botaoFechar = document.getElementById('leitor-fechar');
    var botaoQr = document.getElementById('btn-ler-qrcode');
    var botaoBarras = document.getElementById('btn-ler-codigo');
    if (!modal || !window.LeitorCodigoBarras) return;

    var API_BASE = (window.APP_CONFIG && window.APP_CONFIG.API_BASE_URL) || '/api';
    var ERROS = LeitorCodigoBarras.ERROS;

    // Formatos aceitos em cada etapa. Para aceitar outro, basta incluí-lo na lista.
    // O código de barras traz o CPF; a simbologia exata ainda não é conhecida.
    var FORMATOS_BARRAS = ['code_128', 'ean_13', 'ean_8', 'code_39', 'itf', 'codabar'];
    var MODOS = {
        qr: {
            titulo: 'Leitura da carteirinha',
            instrucao: 'Posicione o QR Code da carteirinha dentro do quadrado.',
            guia: 'qr',
            formatos: ['qr_code']
        },
        barras: {
            titulo: 'Vincular carteirinha',
            // Falado sempre: é o resultado da leitura do QR.
            anuncio: 'Aluno não encontrado. Leia o código de barras da carteirinha ou procure a administração.',
            instrucao: 'Aluno não encontrado. Leia o código de barras da carteirinha, alinhando-o com a linha vermelha, ou procure a administração.',
            guia: 'barras',
            formatos: FORMATOS_BARRAS
        },
        barrasDeNovo: {
            titulo: 'Vincular carteirinha',
            instrucao: 'Leia o código de barras da carteirinha, alinhando-o com a linha vermelha.',
            guia: 'barras',
            formatos: FORMATOS_BARRAS
        },
        barrasDireto: {
            titulo: 'Leitura do código de barras',
            instrucao: 'Alinhe o código de barras da carteirinha com a linha vermelha.',
            guia: 'barras',
            formatos: FORMATOS_BARRAS
        }
    };

    var MENSAGENS_ERRO = {};
    MENSAGENS_ERRO[ERROS.PERMISSAO_NEGADA] = 'Permissão para usar a câmera foi negada. Libere o acesso nas configurações do navegador.';
    MENSAGENS_ERRO[ERROS.SEM_CAMERA] = 'Nenhuma câmera foi encontrada neste dispositivo.';
    MENSAGENS_ERRO[ERROS.SEM_SUPORTE] = 'Este navegador não permite ler códigos pela câmera.';
    MENSAGENS_ERRO[ERROS.CAMERA_OCUPADA] = 'A câmera está sendo usada por outro aplicativo.';
    MENSAGENS_ERRO[ERROS.TEMPO_ESGOTADO] = 'Nenhum código foi reconhecido. Tente aproximar ou iluminar melhor o código.';
    MENSAGENS_ERRO[ERROS.ERRO_DESCONHECIDO] = 'Não foi possível ler o código. Tente novamente.';
    var ERRO_REDE = 'Não foi possível consultar o servidor. Verifique a conexão e tente novamente.';
    var ALUNO_NAO_ENCONTRADO = 'Aluno não encontrado. Procure a administração.';
    var TEMPO_ESGOTADO_BARRAS = 'Nenhum código de barras foi reconhecido. Se a imagem estava borrada, afaste um pouco a carteirinha; use boa luz e evite reflexo.';

    // Webcam de computador costuma ter foco fixo: de perto o código borra. Se a
    // leitura do código de barras demora, a tela orienta (sem falar).
    var ESPERA_DICA_MS = 6000;
    var DICA_BARRAS = 'Não está lendo? Afaste a carteirinha devagar até as barras ficarem nítidas na imagem, com boa luz e sem reflexo.';

    // Uma sessão vai da abertura até o fechamento do modal; fechar cancela tudo.
    var sessao = null;

    // --- Fala (funções definidas em app.js) ---
    // falar: só no modo de acessibilidade. anunciar: sempre (resultado da leitura).
    function falar(texto) {
        if (typeof window.falar === 'function') window.falar(texto);
    }

    function anunciar(texto) {
        if (typeof window.falarSempre === 'function') window.falarSempre(texto);
    }

    // O Safari do iOS só deixa o site falar se a primeira fala nascer de um toque.
    // Chamado no clique do botão, "destrava" a fala para o resultado da leitura.
    function destravarFala() {
        if (!window.speechSynthesis || typeof SpeechSynthesisUtterance !== 'function') return;
        var silencio = new SpeechSynthesisUtterance(' ');
        silencio.lang = 'pt-BR';
        silencio.volume = 0;
        window.speechSynthesis.speak(silencio);
    }

    function mostrar(texto, falarTambem) {
        mensagem.textContent = texto;
        if (falarTambem) falar(texto);
    }

    // Estado final de erro: câmera fechada, mensagem no modal e na tela, e fala
    // (sempre, se for o resultado da leitura; senão, só no modo de voz).
    // textoFala: o que é falado, quando diferente do que aparece (ex.: sem o CPF).
    function encerrarComErro(texto, falarSempre, textoFala) {
        var fala = textoFala || texto;
        camera.hidden = true;
        botaoFechar.textContent = 'Fechar';
        mostrar(texto, false);
        if (falarSempre) anunciar(fala); else falar(fala);
        if (typeof window.mostrarFeedback === 'function') window.mostrarFeedback(texto, 'erro-validacao');
    }

    // "Aluno não encontrado (CPF lido: ...). Procure a administração." — o CPF
    // aparece na tela para conferir a leitura, mas não é falado.
    function comLido(mensagem, valorLido) {
        var lido = LeitorCodigoBarras.descreverLido(valorLido);
        return mensagem.replace(/\.\s*/, ' (' + lido + '). ');
    }

    function mostrarDica() {
        if (!dica) return;
        var texto = DICA_BARRAS;
        var w = video.videoWidth, h = video.videoHeight;
        if (w && h && w * h <= 1280 * 720) {
            texto += ' Esta câmera tem pouca resolução (' + w + '×' + h + ') para código de barras: se não ler, ' +
                'faça a primeira leitura (QR Code e código de barras) pelo celular; depois o QR Code basta aqui.';
        }
        dica.textContent = texto;
        dica.hidden = false;
    }

    function esconderDica() {
        if (!dica) return;
        dica.hidden = true;
        dica.textContent = '';
    }

    function sessaoAtiva(s) {
        return sessao === s && !s.controle.signal.aborted;
    }

    // --- Etapas ---

    function abrirSessao(botao) {
        if (typeof window.pausarAssistenteDeVoz === 'function') window.pausarAssistenteDeVoz();
        destravarFala();
        var s = { controle: new AbortController(), botao: botao };
        sessao = s;
        botaoFechar.textContent = 'Cancelar';
        fecharManual();
        modal.showModal();
        return s;
    }

    function iniciarPeloQr() {
        var s = abrirSessao(botaoQr);
        ler(s, MODOS.qr).then(function (codigo) {
            if (codigo !== null) buscarPorCodigo(s, codigo);
        });
    }

    // Só o código de barras: identifica pelo CPF, sem vincular o QR.
    function iniciarPeloCodigoDeBarras() {
        var s = abrirSessao(botaoBarras);
        ler(s, MODOS.barrasDireto).then(function (cpf) {
            if (cpf === null) return;
            mostrar('Buscando aluno...', false);
            chamarApi(s, '/carteirinha/cpf', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ cpf: cpf })
            }).then(function (r) { tratarRespostaPorCpf(s, r, cpf); });
        });
    }

    // Abre a câmera no modo indicado; resolve com o valor lido ou null (cancelado/erro).
    function ler(s, modo) {
        titulo.textContent = modo.titulo;
        guia.className = 'modal-leitor__guia modal-leitor__guia--' + modo.guia;
        camera.hidden = false;
        if (modo.anuncio) {
            mostrar(modo.instrucao, false);
            anunciar(modo.anuncio);
        } else {
            mostrar(modo.instrucao, true);
        }

        // Cada leitura tem seu próprio controle: o vínculo manual para a câmera
        // sem encerrar a sessão; fechar o modal encerra tudo.
        var leitura = new AbortController();
        s.leitura = leitura;
        if (s.controle.signal.aborted) leitura.abort();
        else s.controle.signal.addEventListener('abort', function () { leitura.abort(); });

        esconderDica();
        var timerDica = modo.guia === 'barras' ? setTimeout(function () {
            if (sessaoAtiva(s) && !camera.hidden) mostrarDica();
        }, ESPERA_DICA_MS) : null;

        return LeitorCodigoBarras.ler({
            video: video,
            signal: leitura.signal,
            formatos: modo.formatos,
            // Código de barras só vale com os dígitos do CPF certos (descarta leitura parcial).
            validar: LeitorCodigoBarras.cpfOuQr
        })
            .then(function (resultado) {
                clearTimeout(timerDica);
                esconderDica();
                camera.hidden = true;
                return resultado.valor;
            }, function (erro) {
                clearTimeout(timerDica);
                esconderDica();
                if (erro.codigo === ERROS.CANCELADA) {
                    // Vínculo manual aberto: a câmera parou, o modal continua.
                    if (s.manual && sessaoAtiva(s)) return null;
                    // Ex.: usuário saiu da aba. A câmera já foi liberada; fecha o modal.
                    if (sessao === s && modal.open) modal.close();
                    return null;
                }
                console.warn('Leitura de código falhou:', erro.codigo, erro.causa || erro);
                var texto = erro.codigo === ERROS.TEMPO_ESGOTADO && modo.guia === 'barras'
                    ? TEMPO_ESGOTADO_BARRAS
                    : MENSAGENS_ERRO[erro.codigo] || MENSAGENS_ERRO[ERROS.ERRO_DESCONHECIDO];
                if (sessaoAtiva(s)) encerrarComErro(texto);
                return null;
            });
    }

    function buscarPorCodigo(s, codigo) {
        mostrar('Buscando aluno...', false);
        chamarApi(s, '/carteirinha?codigo=' + encodeURIComponent(codigo), { method: 'GET' })
            .then(function (r) {
                if (!r) return;
                if (r.ok && r.dados.aluno) return concluir(s, r.dados);
                if (r.status === 404 && r.dados.status === 'nao_encontrado') return pedirCodigoDeBarras(s, codigo);
                if (r.status === 429) return encerrarComErro(r.dados.mensagem, true);
                encerrarComErro(r.dados.mensagem || ERRO_REDE);
            });
    }

    // de novo: volta do vínculo manual (sem repetir o aviso falado).
    function pedirCodigoDeBarras(s, codigo, deNovo) {
        s.codigoPendente = codigo;
        linkManual.hidden = false;
        ler(s, deNovo ? MODOS.barrasDeNovo : MODOS.barras).then(function (cpf) {
            if (cpf === null) return;
            linkManual.hidden = true;
            mostrar('Vinculando carteirinha...', false);
            chamarApi(s, '/carteirinha/vincular', {
                method: 'POST',
                headers: { 'Content-Type': 'application/json' },
                body: JSON.stringify({ codigo: codigo, cpf: cpf })
            }).then(function (r) { tratarRespostaPorCpf(s, r, cpf); });
        });
    }

    // Resposta das buscas pelo CPF do código de barras (direto ou no vínculo).
    function tratarRespostaPorCpf(s, r, valorLido) {
        if (!r) return;
        if (r.ok && r.dados.aluno) return concluir(s, r.dados);
        if (r.status === 404) return encerrarComErro(comLido(ALUNO_NAO_ENCONTRADO, valorLido), true, ALUNO_NAO_ENCONTRADO);
        if (r.dados.status === 'cpf_invalido') {
            return encerrarComErro(comLido(r.dados.mensagem, valorLido), true, r.dados.mensagem);
        }
        // Carteirinha já vinculada, muitas tentativas: também são resultado da leitura.
        if (r.status === 409 || r.status === 429) {
            return encerrarComErro(r.dados.mensagem, true);
        }
        encerrarComErro(r.dados.mensagem || ERRO_REDE);
    }

    // --- Vínculo manual (administração) ---
    // QR sem vínculo e código de barras que não lê: a administração digita o CPF
    // e um código do app autenticador (de uso único; nada de sessão de login).

    function abrirManual() {
        var s = sessao;
        if (!s || !s.codigoPendente) return;
        s.manual = true;
        if (s.leitura) s.leitura.abort();
        camera.hidden = true;
        esconderDica();
        linkManual.hidden = true;
        titulo.textContent = 'Vincular carteirinha';
        mostrar('A administração digita o CPF do aluno e o código atual do app autenticador.', true);
        limparManual();
        botaoVoltarManual.hidden = !!s.semLeitura;
        botaoFechar.textContent = 'Cancelar';
        formManual.hidden = false;
        campoCpf.focus();
    }

    function limparManual() {
        campoCpf.value = '';
        campoCodigo.value = '';
        erroManual.hidden = true;
        erroManual.textContent = '';
        botaoEnviarManual.disabled = false;
    }

    function fecharManual() {
        formManual.hidden = true;
        linkManual.hidden = true;
        limparManual();
    }

    function erroNoManual(texto, campo) {
        erroManual.textContent = texto;
        erroManual.hidden = false;
        falar(texto);
        if (campo) campo.focus();
    }

    function enviarManual(evento) {
        evento.preventDefault();
        var s = sessao;
        if (!s || !s.codigoPendente || botaoEnviarManual.disabled) return;
        var cpf = campoCpf.value.replace(/\D/g, '');
        var codigoApp = campoCodigo.value.replace(/\s/g, '');
        if (cpf.length !== 11) return erroNoManual('Digite os 11 números do CPF.', campoCpf);
        if (!/^\d{6}$/.test(codigoApp)) return erroNoManual('Digite os 6 números do código do app autenticador.', campoCodigo);

        erroManual.hidden = true;
        botaoEnviarManual.disabled = true;
        chamarApi(s, '/carteirinha/vincular-manual', {
            method: 'POST',
            headers: { 'Content-Type': 'application/json' },
            body: JSON.stringify({ codigo: s.codigoPendente, cpf: cpf, codigoAutenticador: codigoApp })
        }).then(function (r) {
            botaoEnviarManual.disabled = false;
            if (!r) return;
            if (r.ok && r.dados.aluno) {
                fecharManual();
                return concluir(s, r.dados);
            }
            campoCodigo.value = ''; // cada código do app vale uma vez
            erroNoManual(r.dados.mensagem || ERRO_REDE, r.status === 404 || r.status === 400 ? campoCpf : campoCodigo);
        });
    }

    function voltarALeitura() {
        var s = sessao;
        if (!s || !s.codigoPendente) return;
        s.manual = false;
        fecharManual();
        pedirCodigoDeBarras(s, s.codigoPendente, true);
    }

    /**
     * Abre direto o vínculo manual para um QR já lido (usado pelo modo ao vivo,
     * que tem a própria câmera). opcoes.aoConcluir(dados) recebe o aluno
     * identificado; opcoes.aoFechar() é chamado se o modal fechar sem vínculo.
     */
    window.abrirVinculoManual = function (codigo, opcoes) {
        var s = abrirSessao(null);
        s.codigoPendente = codigo;
        s.semLeitura = true;
        s.aoConcluir = opcoes && opcoes.aoConcluir;
        s.aoFechar = opcoes && opcoes.aoFechar;
        abrirManual();
    };

    // Aluno identificado: fecha o modal e devolve o fluxo ao formulário (app.js).
    function concluir(s, dados) {
        if (!sessaoAtiva(s)) return;
        sessao = null;
        modal.close();
        if (typeof s.aoConcluir === 'function') return s.aoConcluir(dados);
        if (typeof window.aplicarAlunoIdentificado === 'function') {
            window.aplicarAlunoIdentificado(dados.aluno, dados.mensagem);
        }
    }

    // Resolve com { ok, status, dados } ou null se a sessão foi encerrada.
    function chamarApi(s, caminho, opcoes) {
        opcoes.signal = s.controle.signal;
        return fetch(API_BASE + caminho, opcoes)
            .then(function (resposta) {
                return resposta.json().catch(function () { return {}; }).then(function (dados) {
                    return { ok: resposta.ok, status: resposta.status, dados: dados || {} };
                });
            })
            .then(function (r) { return sessaoAtiva(s) ? r : null; }, function (erro) {
                if (!sessaoAtiva(s)) return null;
                console.warn('Falha ao consultar a carteirinha:', erro);
                encerrarComErro(ERRO_REDE);
                return null;
            });
    }

    // --- Eventos ---

    if (botaoQr) botaoQr.addEventListener('click', iniciarPeloQr);
    // Usado pelo assistente de voz (app.js) quando o aluno diz "sim" para ler a carteirinha.
    window.iniciarLeituraQr = iniciarPeloQr;
    if (botaoBarras) botaoBarras.addEventListener('click', iniciarPeloCodigoDeBarras);
    linkManual.addEventListener('click', abrirManual);
    formManual.addEventListener('submit', enviarManual);
    botaoVoltarManual.addEventListener('click', voltarALeitura);

    botaoFechar.addEventListener('click', function () {
        if (modal.open) modal.close();
    });

    // Fechar (botão, Esc ou fim do fluxo) cancela câmera e consultas pendentes.
    modal.addEventListener('close', function () {
        esconderDica();
        fecharManual();
        if (sessao) {
            var s = sessao;
            s.controle.abort();
            sessao = null;
            if (s.botao) s.botao.focus();
            if (typeof s.aoFechar === 'function') s.aoFechar();
        }
    });
})();
