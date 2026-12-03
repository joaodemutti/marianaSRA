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

        return LeitorCodigoBarras.ler({ video: video, signal: s.controle.signal, formatos: modo.formatos })
            .then(function (resultado) {
                camera.hidden = true;
                return resultado.valor;
            }, function (erro) {
                if (erro.codigo === ERROS.CANCELADA) {
                    // Ex.: usuário saiu da aba. A câmera já foi liberada; fecha o modal.
                    if (sessao === s && modal.open) modal.close();
                    return null;
                }
                console.warn('Leitura de código falhou:', erro.codigo, erro.causa || erro);
                if (sessaoAtiva(s)) encerrarComErro(MENSAGENS_ERRO[erro.codigo] || MENSAGENS_ERRO[ERROS.ERRO_DESCONHECIDO]);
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

    function pedirCodigoDeBarras(s, codigo) {
        ler(s, MODOS.barras).then(function (cpf) {
            if (cpf === null) return;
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

    // Aluno identificado: fecha o modal e devolve o fluxo ao formulário (app.js).
    function concluir(s, dados) {
        if (!sessaoAtiva(s)) return;
        sessao = null;
        modal.close();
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

    botaoFechar.addEventListener('click', function () {
        if (modal.open) modal.close();
    });

    // Fechar (botão, Esc ou fim do fluxo) cancela câmera e consultas pendentes.
    modal.addEventListener('close', function () {
        if (sessao) {
            var botao = sessao.botao;
            sessao.controle.abort();
            sessao = null;
            if (botao) botao.focus();
        }
    });
})();
